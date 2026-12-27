# Architecture

## Overview

```mermaid
flowchart LR
    app[Your application] -->|POST message| api[API]
    others[GitHub, Stripe and others] -->|signed POST| api
    api -->|one transaction| db[(PostgreSQL)]
    people[Your team] --> dashboard[Dashboard]
    dashboard --> db
    db -->|claim: SKIP LOCKED + lease| dispatcher[Dispatcher]
    dispatcher --> workers[Workers]
    workers -->|signed POST| receivers[Endpoints of your customers]
    workers -->|result| db
```

One Spring Boot application, and any number of equal nodes on one database. No node is special and none keeps state
that others need.

| Module | Content |
|---|---|
| `signature` | Signing and verifying. No dependencies, Java 17, because receivers use it too |
| `client` | Java library for sending. No dependencies, Java 17, because it runs inside other applications |
| `client-ts` | TypeScript library for sending and for checking signatures. No dependencies, not part of the Maven build |
| `server` | Packages by feature: `tenant`, `consumer`, `endpoint`, `message`, `delivery`, `source` (webhooks of others), `notice` (what SignalFerry tells the team itself), `activity` (who has changed what), `account` (people and sign-in), `portal` (links and sign-in for customers), `mail`, `encryption`, `dashboard` (the pages of both) |
| `e2e` | Starts real server processes: crash test, replacement of the master key, backup, benchmark |

**Data:** a *tenant* sends webhooks and has *consumers* (its customers), who have *endpoints*. A *message* creates one
*delivery* per matching endpoint, and every try is an *attempt*.

## The life of a delivery

1. The API stores the message and its deliveries in one transaction, then answers `202`.
2. The dispatcher claims due deliveries. A claim sets a lease: `next_attempt_at` moves 60 s ahead and `lease_id` gets a
   new value.
3. A worker decrypts the secrets, applies the template if the endpoint has one, signs the body and sends the request with a
   hard limit of 15 s.
4. The result is saved only if `lease_id` is still the same.

If a node dies between 2 and 4, the lease ends and another node takes the delivery. If a node was only slow, its late
result does not match the lease any more and is dropped. So a delivery can be **sent twice but not lost**. Exactly-once
delivery over HTTP is impossible: when an answer gets lost, the sender cannot know whether the request was handled.

## Decisions

### The queue is a PostgreSQL table, not Kafka

The message and its deliveries have to be stored together; with a separate broker that needs an outbox. Every delivery
also has its own retry time and every endpoint its own limit, which a partitioned log does not offer. One system less
to run matters for a small team. **Price:** the database limits the throughput, at 2,000 to 3,400 deliveries per second on
a desktop computer. That is far above what the first customers need.

### SQL instead of JPA

The claim query uses `SKIP LOCKED`, lateral joins and `UPDATE ... RETURNING`. An ORM would hide exactly the part that
has to be understood.

### Endpoints are picked first, deliveries second

Taking the oldest due deliveries is simpler, but then one dead endpoint with a long backlog fills every batch. The
query picks ready endpoints, and each of them gives only as many deliveries as it has free slots.

Tenants take turns in the same way: first the endpoint of every tenant that has waited longest, then everybody's second
one. One tenant gets at most half of the slots of a node (`max-in-flight-per-tenant`), so there is always room for the
others. **Price:** an installation with a single tenant and slow receivers uses only half of its slots until this
setting is raised.

### Only the first delivery in a line is in the queue

Deliveries with the same ordering key for the same endpoint stand in a line. Looking for earlier ones in every claim would be
simple, but with a line of 100,000 waiting deliveries every search would read all of them. So a delivery that has to wait is
marked as `blocked`, and the index of the queue does not contain it. Whoever finishes the first one unblocks the next in the
same transaction. Measured with ten and with 100,000 waiting deliveries: a claim takes 0.4 to 0.7 ms and saving a result
0.7 to 1.1 ms, the long line is not slower.

That needs a lock. Otherwise a new message could see the first delivery unfinished at the moment when it is saved as
finished, and wait for it forever. So everybody who changes a line takes a lock for the key first, and this also
gives messages from two servers one clear order. The place in the line is a number from the database and not a time, because
clocks differ. A unique index allows only one delivery per line that can be sent, in case the code is wrong: without the lock,
the test fails at this index.

Old messages are deleted, and the first one in a line may be among them. The clean-up looks for lines without a first
delivery afterwards and repairs them. The same step follows when many failed deliveries are sent again, because one
transaction cannot lock any number of lines.

**Price:** a line can never be faster than the receiver: with an answer after 20 ms it is less than 50 events per second. An
event that is never accepted holds up its line until all attempts are used, about three days, or until somebody skips it. If
events come faster than that, the line grows, so what waits is deleted after the retention like everything else. And a
receiver that has given no answer in time may still be working on an event when it gets the next one.

### Circuit breaker in the database

After 5 failures in a row an endpoint rests for 30 s, then 1 min, up to 15 min, and gets one trial request each time.
After 5 days with nothing but failures it is switched off. The state is in the endpoint row, so all nodes share it.
Failures of requests that were already running when the circuit opened are not counted.

### Old messages are deleted row by row, without partitions

Dropping a partition is cheaper than deleting rows. But partitions by time would take away two guarantees: an
idempotency key could only be unique within one partition, and every tenant would have to keep its history for the same
time. So it was measured first. On the desktop computer of the benchmark, 16,000 to 27,000
messages per second were deleted while nothing else ran, and 8,000 to 12,000 while new messages kept coming, whose
deliveries did not get slower. A node delivers about 3,000 per second, so the clean-up is far ahead.

The job runs every ten minutes on one node at a time and deletes 500 messages per transaction. If it meets somebody
else's lock, it gives way after 200 ms and continues with the next run. A message stays while one of its deliveries is
still being tried. What waits for a paused or disabled endpoint is deleted, otherwise it would stay forever.
**Price:** an idempotency key is forgotten together with its message, and the files of the database do not shrink; the
space is used again for new messages.

### The limit of messages per second is shared, but not exact

One counter in the database, written for every message, would make all messages of a tenant wait for the same row. A
counter in every node would multiply the limit by the number of nodes. So there is a bucket of tokens in the database,
and a node takes enough for a tenth of a second at once. The table is not logged: after a crash of the database
everybody starts with a full bucket. **Price:** a node that has taken tokens and gets no more messages keeps them, and
until it uses them the tenant has up to a tenth of a second's worth less.

### Messages of a month are counted exactly, and refused almost exactly

A plan allows a number of messages per calendar month. Counting the messages in the table does not work, because old ones
are deleted. So every message adds 1 to a counter in the same transaction that stores it. If the transaction fails, or the
idempotency key was seen before, nothing is counted, and a crash cannot make the two numbers differ.

A single counter would make all messages of a tenant wait for each other. There are 16 for each tenant and month, each
message picks one at random, and their sum is the result. Eight runs, in turn with and without the counter and with a
single tenant that sends as fast as it can, show no difference: 3,700 to 4,200 messages per second were accepted with it, and
2,500 to 5,000 without.

Adding them up for every message would cost more than the rest. A node knows the sum for a second, and adds what it has
stored itself. So with several nodes or many requests at once, a few more messages than allowed can get through, in
favour of the customer. A refused message gets 402 and not 429: programs repeat a 429 after a moment, and here that would
not help before the next month. Paying customers are not refused at all, because a lost event costs them more than an extra
message costs us.

Plans are settings and not rows in the database, so prices change with a deployment like everything else. The database
contains only the id of the plan. If a tenant has one that the settings do not contain, the server does not start:
otherwise a typing mistake would put a paying customer on the free plan. **Price:** the first month after an update to this
version starts with the messages that still exist, and months before that are missing.

### Only the clock of the database

Due times and leases are compared with `now()` in SQL. Clocks of nodes that differ cannot break anything.

### SSRF: check the address at the moment of connecting

Customers choose the URLs, so the server must not become a door into the internal network. Checking the host when the
endpoint is created is not enough: the DNS answer can change later. The HTTP client gets a resolver that refuses
private, loopback, link-local and other special addresses, and it connects to exactly the addresses that were checked.
Redirects are not followed.

### A broken kept-alive connection is replaced at once

Found with the benchmark: 1.8 % of the first attempts failed although the receiver was healthy. It had closed idle
connections at the moment when the next request was sent over them. If that happens on a reused connection, the request
is now repeated immediately. On a new connection it is a real failure and goes through the normal schedule.

### No virtual threads for now

The first version used them, and requests stalled with an idle processor in the benchmark. A thread dump showed all
virtual threads inside a wait of 10 microseconds. The reason is a bug in the JDK:
[JDK-8370887](https://bugs.openjdk.org/browse/JDK-8370887) can break the heap of timers, so short waits hide behind
long ones. A small program without this project confirmed it on 25.0.1: sleeps of a few milliseconds took up to 12.8 s
on virtual threads and at most 6 ms longer than asked on platform threads. The fix is in 25.0.3.

A node makes at most 256 requests at once, and platform threads handle that easily. Virtual threads become interesting
again when that limit grows to thousands.

### The server renders the dashboard

The pages are Thymeleaf templates, plus one style sheet and one script without any library. A single-page application
would need a second build, a public API for everything the pages show, and a place for tokens in the browser. The script
only adds comfort: local times, copy buttons, live progress, the tooltip of the chart. **Price:** a click loads a new
page.

### Three doors that do not accept each other's key

The dashboard uses a session cookie and tokens in forms. The API uses bearer tokens, and its filter chain never looks at
the session. So a page of somebody else cannot use the cookie of a signed-in person to call the API.

The portal is the third door, with its own filter chain and its own cookie, which browsers send only below `/portal`. A
customer can never be taken for a member of the team, and a colleague who tries the portal stays signed in to the
dashboard.

### The demo on the start page is no imitation

Every visitor is a consumer of an ordinary tenant and has one endpoint, so the events go through the same queue, the same
signature and the same retries as all others. The page shows the log of these deliveries. The receiver is in this server too,
but SignalFerry calls it at the public address like a stranger. So the check of addresses needs no exception. The receiver
verifies the signature and repeats the headers in its answer; SignalFerry keeps the start of every answer, and the page
takes them from there.

Strangers write into the database here, so there are limits: per address, for all visitors together, and one hour until
everything of a visitor is deleted. Whoever only opens the page leaves nothing behind.

### Customers get a link and no account

The application of the tenant knows its users already. So it asks the API for a link into the portal and redirects the
browser to it, and nobody needs another password. The browser gets a session of four hours, and SignalFerry does not know
who the person is, only which customer it belongs to.

A link works until it ends, usually for ten minutes, and not only once: programs that show previews or look for viruses
open links before people do, and they would use it up. **Price:** whoever sees the link in this time gets in as well.
`DELETE` on the same address ends all links and sessions of the customer at once. A lock on the consumer makes sure that
nobody slips in at the same moment.

The portal is a page of its own and cannot be put into a frame. Browsers block cookies in frames of other websites more
and more, and a page in a frame can be covered by another one that steals clicks.

### The pages exist once, for teams and for customers

A `Scope` says whose data a request may show and where the neighbouring pages are. The pages for endpoints and deliveries
take the consumer only from there, so in the portal no parameter of the request can choose another one. The tests ask
Spring for all pages and actions of the portal and try each of them with the ids of another customer, so a new one is
tested without anybody thinking of it.

A customer shares the limits of the tenant with all others. So the portal has limits of its own: 20 endpoints, and 60 test
events or repeated deliveries in 15 minutes.

### The list of events describes and does not restrict

It would be easy to refuse messages whose type is not in the list. But then a new version of an application loses events
because somebody has forgotten a description. So sending and delivering never look at the list. The dashboard compares it
with the latest messages and shows what is missing. It takes a sample, the last 50 messages of each of the 100 newest
consumers, because an exact answer would need another index on the table that grows fastest.

The dashboard does not offer a real message as an example, although that would be convenient: every customer of the tenant
sees the examples, and a real payload belongs to one of them.

In the form of an endpoint, "every event" is a choice of its own. With check boxes alone, taking away the last one would
turn "only invoices" into "everything". A filter of the endpoint that is not in the list stays there as one more check
box, so nobody loses it by saving the form.

### A test says that it is one, inside the signature

A test with the example of `order.paid` is only useful if it looks like the real thing. But then a receiver could ship
goods for an invented order. So the body of every test contains `"test": true`. A header would be easier to read, but the
signature does not cover headers: somebody on the way could turn a real event into a "test" that the receiver ignores.

The database marks these messages too, so the lists of deliveries can show which `order.paid` was only a test.

With a template the receiver sees only what the template contains, so `"test": true` can be missing. Adding it anyway is no
way out, because the template is there for receivers that want exactly their own format. The page says so next to the button.

### An event of somebody else is an ordinary message

GitHub, Stripe and others send to a source, and what they send is stored as a message of the consumer. There is no second
queue and no second log, so retries, order of tenants, limits and replays were there from the beginning.

Every sender has other rules for the signature, for the name of an event and for its id. They are one enum with five
constants, not something that a tenant can configure: a mistake there would let everybody in, and it would look as if it
worked. Whoever is not in the list can use Standard Webhooks, or a secret at the end of the address.

Anybody can call the address, so the order matters. The signature is checked first, over the bytes as they came. Only then the
body is parsed, the limits are used up and something is stored. A wrong request costs one read, and at most every five
seconds one write that notes the reason at the source. The sender is a program and nobody reads the answers it gets, so the
reason has to be where somebody looks.

The id of the sender becomes the idempotency key, together with the id of the source. For an application the same key with
other contents is an error. Here the key alone decides, because Stripe changes a field of the event with every repetition.

Events of sources are not reported as missing in the list of events: GitHub alone has more than two hundred, and the list is
for those that the tenant invents itself. An endpoint can choose all events of a source at once.

**Price:** a secret at the end of an address can turn up in the logs of the program that sends, and of a proxy in between.
SignalFerry shows it once and stores it encrypted, but whoever has the address can send.

### A template is JSON with holes, not a program

Other services run JavaScript of their customers to change a payload. That can do everything, and it needs a prison: code of
strangers must not read files, call other services or run forever. A usual template engine is not made for strangers either.
Here a template is JSON, and its texts can contain paths into the event. There are no conditions, no loops and no functions,
so there is nothing to break out of, and the result is always correct JSON: a quotation mark in the name of a customer cannot
end a text and begin a new field.

Even so a small template could make a lot of work: hundreds of placeholders that all read every element of a long list. One
run may visit 200,000 values, and the body may be 64 KB larger than the event. The worst inputs we could think of take 3 to
5 ms on a desktop computer, a usual one about 5 µs, which the benchmark does not notice. Names of
fields and paths are checked when somebody saves the template, so most mistakes never reach an event.

The database stores the event, and the template is applied for every attempt. So correcting a template repairs the deliveries
that are still waiting, and an event with ten endpoints is stored once. **Price:** what an older attempt has really sent
is not stored. If the template has changed since, the page of the delivery says so. A template that fails is not the fault of
the receiver: the attempt is recorded, but the circuit breaker does not count it.

**Price of the small language:** "write this date differently" is impossible. If many people ask for it, functions such as
`{{ data.date | date }}` can be added without changing existing templates.

### Conditions decide before there is a delivery

An endpoint can ask for events with a certain content. This is checked when the message arrives, in the transaction that
stores it, and an event that does not fit never becomes a delivery. The other way would be a delivery with the state
"skipped". It would answer the question why something has not come, but with a condition such as "only from Poland" most rows
in the largest table would say that nothing happened, and the queue would have to step over them. So the page answers the
question in another way: it checks the last ten events of the consumer with the conditions as they are now, also while
somebody changes them. **Price:** there is no record of what an event has missed because of conditions that have changed since.

PostgreSQL could do the comparison itself, with `jsonb` and its path language. Then the text of a customer would be a program
for the database, and the preview would need the same rules a second time. In Java one class decides for real events and for
the preview, and it uses the paths of the templates, so people learn them once.

Whoever sends the event waits for this check, and a strange condition of one customer must not be a reason to refuse it. So
an endpoint can have 20 conditions with 50 values each, and one check may make 200,000 comparisons. If that is not enough, the
event is sent: one too many is better than one that is lost. On the computer of the author, two conditions for an order take
0.004 ms, and the worst event of 256 KB that could be built took 8 ms. Reading a number is slower than comparing a text, so it
happens once for every value and counts as more than one comparison.

**Price of the simple form:** all conditions have to be true, and there is no "or" between two fields. A list of lines is
something that everybody can read and a form can show. Brackets are not. Two endpoints with the same URL do the same, except
that an event that fits both arrives twice.

### Headers of an endpoint can be written and not read

Many receivers want a key in a header, and this key opens somebody else's system. So its value goes only one way: it is
encrypted like a signing secret, the API and the pages know only the names, and whoever wants to change one header does not
need the values of the others.

Hiding a value is worth little if it can be sent somewhere else. Everybody who may edit an endpoint could enter the URL of an
own server and read the headers there. Therefore headers do not move to a new URL: the API refuses the change until every
value is given again or removed, and the form removes them after it has said so. A comparison of the host alone is not enough,
because on services such as hooks of automation tools every customer has another path on the same host. **Price:** after a
small correction of the URL, somebody has to find the key again.

The log of a delivery keeps the beginning of the answer, and servers for tests like to answer with the whole request. The
values are taken out before the answer is cut and stored. This finds them as they were sent and with escaped slashes, but not
in every form that a receiver could give them.

A few names are refused: those of the signature, because a receiver must be able to trust them, and those of the connection and
the body. A value has no line breaks, so nobody can smuggle in another header. All headers of an endpoint are one encrypted
value in its row, which the claim of a delivery reads anyway.

### Sessions are in PostgreSQL

Any node can answer any request, and a restart signs nobody out. Ending the sessions of a removed member or after a new
password is one `DELETE` that works for all nodes. Visitors who are not signed in get no session, so bots that open the
login page write nothing into the database.

### Guessing passwords is slowed down per account and address

Ten tries for one account from one address, and 50 for all accounts from one address, in 15 minutes. The counters are in
the database, and a try is counted before the password is checked, because many parallel tries would slip through
otherwise. There is no limit for an account alone: anybody could use it to lock the owner out. **Price:** somebody with
very many addresses gets more guesses, which is what the minimum of 12 characters is for.

### Roles are read for every request, and what is not marked is closed

The session knows who somebody is, but not what they may do. The role comes from the database with every page, so a new
role counts at once and nobody has to sign in again. One place checks it for the whole dashboard: everybody may look,
editors may act, and an action for owners or for everybody has to say so. An action that somebody forgets to mark is
therefore closed for viewers, and a test goes through all actions that exist.

Only owners create API keys, because a key goes on working after its creator has left the team. Nobody can change or
remove their own membership. That is enough to keep at least one owner in every team, together with a lock for two
owners who remove each other at the same moment.

### An API key gets only what it needs, and new calls are closed for it

A key lies in the configuration of an application for years, and that is where keys get stolen. One that can do
everything lets a stranger add an endpoint and read all events from then on. So a key has either no limits or some of
five rights: `SEND`, `READ`, `ACTIVITY`, `PORTAL` and `MANAGE`. In the dashboard, `SEND` is chosen from the start.

- Every call of the API names its right, and one place checks it before the body is read. A call that somebody forgets to
  mark needs a key without limits, and a test compares all calls that exist with a list.
- There is no right for API keys. A key that can create others could give itself everything.
- `SEND` includes creating consumers and describing events, because applications do that when they start. It would be
  no gain if every application needed `MANAGE` for it.
- `PORTAL` is a right of its own and as dangerous as `MANAGE`: a link into the portal is enough to add an endpoint.
- `ACTIVITY` came later than the others. It is not a part of `READ`, because the log contains email addresses, and the keys
  that exist already would suddenly see them.
- Rights never change, so a key that is in use cannot suddenly fail or suddenly do more. Whoever needs other rights
  creates another key.
- The API creates keys without limits if nothing else is asked for, as it did before there were rights.
- Whether a key is still used is written down at most once a minute, so sending gets no additional write per message.

**Price:** the rights count for all consumers. A version of SignalFerry from before this change does not know them, so after
going back to one, every key can do everything.

### The documentation of the API is the Javadoc of the controllers

What `/docs` shows used to be a list of paths. The explanations existed, but as Javadoc, where only somebody with the source
code finds them. Writing them a second time in annotations would mean two texts, of which one gets old. So the build keeps
the Javadoc in the jar, and one class makes the documentation out of it: the first sentence is the heading of a call,
`@param` explains what one sends, and `@throws` becomes an answer with an error.

- **The documented answers are the real ones.** Every integration test that calls the API compares the status that it gets with
  the documentation. An error that nobody has described makes the test fail that provokes it.
- **No call without an explanation.** A test goes through all calls, all parameters and all fields of the requests.
- What is the same everywhere is added in one place: a missing key, a missing right, a request that is not valid.

**Price:** the Javadoc of controllers and of the records they return is public now, so it has to be written for customers.
Notes for developers belong into normal comments there.

### The log of changes is written with the change

"Who has changed this address?" is asked weeks later, when it is too late to begin writing it down. So every change to
settings and to access leaves an entry with who, what and what it was before.

- The entry is an insert in the transaction of the change. There is no change without an entry and no entry about
  something that was rolled back. `ActivityLog` refuses to work without a transaction, so a service that forgets it fails
  with its first call and not only when it matters.
- The services write the entries and not a filter for requests. Only they know what was there before and whether anything
  has changed: applications repeat `PUT /v1/consumers/{id}` all day long, and that is one entry and not thousands. The
  dashboard, the API and the portal use the same services, so nothing can be changed past the log.
- Who it was comes from the principal of the request. Without a request it was SignalFerry itself, for example when it
  switches off an endpoint. People who join or set a new password with a link are not signed in yet, so they are named
  explicitly.
- A test knows every route that can change something, and either the entries it writes or the reason why there are none.
- An entry contains names and no foreign keys, because it has to outlive the member, the key and the endpoint. Secrets,
  templates and links are never in it, and a test looks for them.
- Links into the portal that an API key creates are not in the log: an application asks for one with every click of a
  customer. What the customer changes afterwards is.

**Price:** the log knows the customer but not the person: a link into the portal says only for which company it is. And it is
no evidence against the operator, who can change the database.

### Somebody who still owes the code is not a member

After the right password, an account with a second factor gets a session with a principal of another type. Every page
asks for a `Member`, so none can mistake one for the other, not even one that is written later. The code turns it into a
real session with a new id.

- A code works once. The database accepts only a time step after the last one, so two nodes cannot accept the same code.
- Six digits can be guessed, so an account gets 30 wrong ones per day, wherever they come from. A right code in between
  does not start the count again. On average a year of guessing succeeds in about 3 of 100 cases, and the member gets an
  email on the first day.
- Recovery codes have 79 random bits and need no limit. So whoever uses up the 30 tries cannot lock the member out.
- Turning the second factor on needs the password, everything else about it needs a code: a session alone is not enough.

### A required second factor is checked with every page and not when signing in

An owner can require a second factor from the whole team. A check when signing in would not be enough: a session goes on
for as long as somebody uses it, and whoever is signed in already would not notice anything. So the check is where the role
is checked too, before every page and every action, and it comes from the database with the same query.

- Closed is the default here too. The page to set it up is marked as open and everything else is not, also pages that are
  written later. A test opens all of them as somebody who has no second factor.
- Whoever requires it needs one first. So the owner knows what it asks of the others and is never the first who cannot go on.
- Moving to a new phone means turning it off and on again. That stays possible, because nothing opens in between.
- Requiring it is one click, and ending that needs a code, like everything that makes accounts less safe.
- API keys and links into the portal are not affected: there is nobody who could type a code.

**Price:** whoever knows the password of a member without a second factor can still set one up in place of the member. The
requirement protects an account only from that moment on. With a mail server the member gets an email
about it, and the team page shows who has none yet.

### Every encrypted value knows its master key

A value starts with the id of the key that has encrypted it. One key encrypts, and any number of others can still read.
So nodes with old and new settings work side by side, and a job encrypts the remaining values again in small batches. It
skips rows that somebody else has locked and comes back to them later.

The usual alternative is a data key in the database that is itself encrypted with the master key. Then only this one
value has to be encrypted again. But whoever has seen the old master key and a copy of the database also has the data
key, so after a leak everything needs a new key anyway. There are few values: usually one for each endpoint and at most
one for each member. **Price:** three rounds of restarts if there are several nodes.

A server compares the database with its keys before it starts to work. Without a key that is needed it stops with the id
of that key. Otherwise it would use up the attempts of every delivery without sending anything.

### A backup leaves out what must not come back

A backup is one file from `pg_dump`. It shows a single moment, although messages keep coming meanwhile. Sessions, links
for a new password or into the portal, waiting emails and counters of wrong tries are left out: a session that has ended
or a link that has been used would work again after restoring.

Restoring writes into a new database first and changes the names at the end. So a damaged file changes nothing, and
somebody who has picked the wrong one can go back.

Another computer fetches the backups; the server does not send them away. Otherwise the server would need a password for the
place where they are, and whoever breaks into the server could delete them there too. The computer that fetches them can also
notice that there are no new ones. A server that has stopped making backups cannot be relied on to say so.

**Price:** with one backup per day, up to a day is lost. Archiving the log of PostgreSQL all the time reduces that to
minutes, but it is one more system to run and to watch. Many providers of PostgreSQL offer it, and SignalFerry works with
it as it is.

### The Java client repeats only what cannot happen twice

When an answer gets lost, the client cannot know whether the server has done the work. A message carries an idempotency
key, and reading, replacing and deleting have the same result twice, so these calls are repeated. Creating an endpoint is
not: the second one would send every webhook to the customer twice. Such a call is only repeated if it has certainly not
been carried out, because there was no connection or the limit was reached.

The client has no dependencies, so it cannot disagree with the application about the version of a JSON library. It reads
the few answers of the API with a small reader of its own, and the payload is passed on as text. **Price:** the caller
turns objects into JSON.

### The proxy repeats by the same rule during an update

There is no server for some seconds during an update, and Caddy lets requests wait until the new one answers. That was not
enough: in one of nine runs of the CI, one call got a `502`. When Tomcat stops, it closes its connections, also one on which
a request has just arrived, and Caddy on its own repeats only `GET`. With the real server and eight restarts under load, 22
calls failed that could have been repeated. Since Caddy has the rule of the clients, none does.

Caddy keeps the body of a request for that until the answer is there, up to 300 KB. It does not repeat `DELETE`: the second
answer would be that there is nothing to delete, and only the client can know what that means. With the real server the
critical moment lasts some milliseconds, so in the CI a [small program](../e2e/proxy/check.mjs) takes its place and closes
the connection of every first attempt.

Webhooks of others are in the list as well. GitHub does not try again, so with a `502` its event would be gone.

**Price:** what could happen twice can still get a `502` in these milliseconds: a new endpoint, a form in the dashboard, or a
message without an idempotency key. A webhook from a program that gives it no id can arrive twice.

### A server fetches the program and does not build it

An update used to be built on the server. In the CI that worked with 1 GB of memory, also while messages kept coming. On a
real server of this size it did not: its disk is slower, the build took the memory, both cores waited for the disk 97% of the
time, and the website gave no answer until the build was stopped.

So the CI builds the image once, after all tests, and a server fetches it. The tag is the commit, and
[update.sh](../scripts/update.sh) asks for the one that it is about to take from Git. So the settings (`Caddyfile`, Compose)
always belong to the program, and a change with a failed test cannot get to a server, because there is no image of it.

The program is built and [trained](#an-update-has-to-be-quick-on-a-slow-disk) on the processor of the CI, and the last stage
runs nothing at all, so the image for ARM needs no emulation. It has to do without the training.

The same script fetches the newest PostgreSQL and Caddy of the same main version, because Docker never does that by itself for an
image that it already has. The order matters. SignalFerry goes first and comes back last, since Caddy lets requests wait while
nobody is there, but passes on the errors of a server without a database. Caddy itself comes at the very end, when nobody
waits any more: its connections do not survive.

**Price:** a change is ready for the servers about 10 minutes later. And they trust two places instead of one: the source and
what the CI has made out of it.

### An update has to be quick on a slow disk

While the old version stops and the new one starts, Caddy lets requests wait. On the real server with 1 GB of memory
that once took 35 seconds. This is not harmless: GitHub gives up after 10 seconds and does not send the event again. The
CPU was not the reason. The download of the new version and the backup had pushed most of the old one out of the memory,
so everything that it did to stop had to be read from the disk first, and the new one came from the same disk.

So now both need less of it:

- **The old one stops only what matters.** That is the dispatcher and the web server. Then it [ends its
  process](../server/src/main/java/io/github/todosievnikolay/signalferry/QuickExit.java). Spring would look through all
  its objects before that and take everything apart after it, and most of them would have to come from the disk.
- **The new one has practised.** The build [runs the program once](../scripts/train.sh), and Java writes down which
  classes it has loaded and linked (an "AOT cache"). A start without a slow disk takes 2.4 seconds instead of 4.9. Java
  can use this file as it is only if it always lies at the same address in the memory. Otherwise it changes all of it at
  every start, which costs 35 MB.
- **There is a rehearsal.** Before the old one is asked to stop, [the update](../scripts/update.sh) starts the new one
  and lets it end at once. After that Docker, Java and the cache are in the memory, while the old one still answers. It
  also shows whether the new one can start here at all.
- **On a small server, only the first of the two compilers of Java works.** That saves another 50 MB. Under the load of
  the test the webhooks are as fast as before.
- **On a small server, less is read at once.** Linux takes the disks of Azure for old ones that turn, and reads 4 MB
  when a program needs a single page. That pushes out what others need. [The
  installation](../scripts/setup-server.sh) sets the usual 128 KB, and this alone halved the waiting.

[A test](../e2e/small-server/run.sh) updates a server with 840 MB of memory and a disk like the one of the real server,
with 500 operations per second, while messages keep coming. With the first version of all this, the longest answer took
20 to 29 seconds in three runs. Now it took 9 to 17 seconds in eight runs, in half of them less than 10. So it is still possible
that an event of GitHub gets lost when it arrives at the beginning of an update.

The obvious solution was tried first: start the new version beside the old one and stop the old one when nobody uses it
any more. With 1 GB of memory it made everything worse. Two servers do not fit, so both were read from the disk again
and again, and requests waited for up to three minutes. Even with everything above it did not get better than one after
the other. A smaller step was tried as well: the new one starts Java, waits until the old one has closed its door, and only
then goes on. It was 2 seconds faster, but both need the same port and the same name for a while, and that was not worth it.

**Price:** the file adds 110 MB to the image. The fixed address is a little less protection against attacks that need a
mistake in Java itself, and until Java 17 it was the normal case. And the option for it is one that a new version of
Java may drop.

### The TypeScript library uses only what every platform has

It is written by hand and not generated from the API description: a generator knows the addresses and the fields, but not
which calls may be repeated. It uses `fetch` and Web Crypto and is compiled without the types of Node, so nothing else can
slip in. The tests run it with Node only.

`fetch` does not say in a standard way whether a request has left the computer. The library knows the codes of Node for
"there was no connection", and everything else counts as "may have been carried out". So on another platform it gives up
on creating an endpoint where it could have tried again, but it never creates two.

`verifyWebhook` returns the content of the webhook. A function that only throws could be called without `await`, and then
the program would go on with a request that nobody has checked.

**Price:** two libraries have to be changed when the API grows. A scenario for each of them runs against the real server,
so a difference is noticed.

### Emails wait in the database

An email is a row that is written in the transaction of its reason, and a job hands it to the mail server a moment
later. So an invitation and its email exist together or not at all, nobody waits for a slow mail server, and when that
server is down, the email is sent later. A row disappears as soon as the server has accepted it, or when the email has
become useless, for example because the link in it has ended. The text is encrypted, because a link for a new password
is worth as much as the password. **Price:** if a node dies between sending and deleting, the email arrives twice, with
the same `Message-ID`.

The health check does not look at the mail server: webhooks must go on without it.

### Every endpoint is reported once, and one email is enough for all

When an endpoint has failed for a day, and when it is switched off, the team gets an email. The endpoint row remembers
what has been reported, and success clears it. All news of a tenant go into one email, at most one per hour: a thousand
customers can share one broken provider.

### A notice is a message to a consumer that is the team itself

Teams want the same news in a channel or in a program of theirs. That needs addresses, signatures, retries, a history, tests
and a format for Slack, and all of this existed already for consumers. So turning notices on creates a consumer that is marked
as the team, and turning them off deletes it. Everything else is the same as for a customer.

The first idea was a fixed key: whoever creates the consumer `signalferry-notices` gets notices. But many applications take
the name that a customer has chosen as the key. A customer with this name would have got the addresses of all others, and
the address of a channel in Slack is a secret. So there is a call of its own, which needs the right `MANAGE`, and the key ends
with a random part that nobody can choose.

A thousand customers can share one broken provider, and a channel with a thousand messages is worth nothing. So news about
endpoints is collected: a job looks for it every minute and sends one notice for each kind of news, with all endpoints in it.
Then the team has ten minutes of peace, and what happens in the meantime comes with the next one. The text names the first ten
customers, and the host if all endpoints have the same, because that is probably where the reason is. Programs get the complete
list. Only a list of more than 100 is split, because receivers do not take a body of any size.

What has happened is written into the endpoint row in the transaction where it happens, next to what the team was told last.
The job takes both and stores the notice in one transaction, so nothing is lost when a node dies, and nothing is told twice.
Activating an endpoint by hand is no news, because it proves nothing. Only the next success is, and only if the team has heard
of the problem. News that is not true any more when its time comes is not told at all. It also waits until the team has an
active endpoint for it, so nothing is lost between turning notices on and adding the address.

Notices are not counted and never refused, because one of them says that all messages of the month are used up. They can
also be about the endpoint that should bring them. This is no endless loop: every state is told once, and nothing is ever
said about a single failed delivery.

The sentence for people names the customer and the host of the endpoint, but not the rest of its address, which can be a
secret and would be read by everybody in the channel. Programs find the whole address in `url`.

**Price:** a notice comes up to eleven minutes after its reason, and an outage that begins just before the job runs becomes
two notices. A program cannot ask for one notice per endpoint, it has to go through the list.

### Strangers cannot use our emails against somebody

- Warnings go to confirmed addresses only, and only a member with a confirmed address can send invitations. An address
  is confirmed with a button behind a link that was sent there; opening the link is not enough, because mail scanners do
  that too.
- One mailbox gets at most 5 emails per hour that strangers can cause, visitors from one network address can ask for
  10 new passwords in 15 minutes, and a team can send 20 invitations per day.
- The answer to "forgot your password" is the same with and without an account, and it is sent before the server looks
  for one, so the time reveals nothing either.
- Names that somebody has chosen are put into one line, so they cannot add a paragraph of their own.

### Secrets are in the answer to the form, not after a redirect

Usually a form redirects afterwards, and the message for the next page waits in the session. Signing secrets, API keys
and invitation links would then be readable in the session table. They are part of the direct answer instead and are
stored nowhere as text.

## Security

- API keys are random and only their SHA-256 is stored. Give each application its own with the rights it needs.
- Signing secrets are encrypted with AES-256-GCM. The endpoint id is part of the authenticated data, so a ciphertext
  copied to another endpoint cannot be read.
- The headers of an endpoint are encrypted in the same way. They are never shown again and do not follow to a new URL.
- The secrets of senders are encrypted in the same way. Without the right signature a webhook of somebody else is not parsed.
- Templates are written by strangers. They can read nothing but the event and its id, and their work is limited.
- Every query of the API and the dashboard contains the tenant id. Objects of others answer `404`, not `403`.
- The secret of the second factor is encrypted in the same way, and recovery codes are stored as SHA-256 only.
- Passwords are hashed with BCrypt (strength 12). An unknown address takes as long as a wrong password.
- The content security policy allows only scripts and styles from own files, so injected text cannot run.
- Links into the portal and its cookies are random, and only their SHA-256 is stored.
- `SIGNALFERRY_ALLOW_PRIVATE_NETWORKS` is for development. With the portal, strangers choose the URLs and see the start of
  the answers, so with this setting they could read from internal services.
- Links in emails use the configured public address and never the `Host` header of a request.
- The server does not start without its own admin token and master key.

## Known limits

- The order of messages is only guaranteed if they have the same ordering key.
- Conditions of an endpoint can only be connected with "and". Nobody can see later which events they have kept back.
- An endpoint has one template for all its events, without conditions, loops and functions. What an older attempt has sent
  is not stored.
- Requests are always `POST` with JSON. An endpoint can have headers of its own, but no other method and no client certificate.
- From the webhooks of others only the body is passed on, not the headers. They can have 256 KB, while GitHub sends up to 25 MB.
- Two senders need two sources. The page of a source shows only what happened last, no matter which of them it was.
- Nobody pays automatically: the operator changes plans by hand, and messages over a soft limit are only counted.
- A new master key comes too late for somebody who has the old one and a copy of the database. Then the signing secrets
  and the headers of endpoints have to be replaced as well, one endpoint after the other.
- If the master key is lost, everything it has encrypted is lost. The server starts again only after these rows have been
  deleted, and every endpoint needs a new signing secret and its headers again.
- Restoring a backup brings back API keys that were revoked after it was made.
- Members cannot change their email address yet.
- An email that the mail server accepted and could not deliver later is not noticed: bounces are not read.
- Everybody who comes into the portal for a customer has the same rights. The log of changes names the customer and not the
  person, and customers cannot see it.
- Signing in and failed attempts to do so are not in the log of changes. It begins with the version that brought it.
- In the portal, customers see the descriptions of their endpoints, also those that the team has written.
- All customers of a tenant see the same list of events. An event that only some of them may know about should not be in it.
- Customers get no emails about their endpoints. Only the team does.
- The rights of an API key count for all consumers. There are no keys for a single one, and none that expire by themselves.
- Viewers see the payloads of messages too.
- The codes of the second factor need a server clock that is right to within half a minute.
- Sign-up and invitations reveal whether an address has an account.
- Behind a reverse proxy, `SIGNALFERRY_FORWARD_HEADERS=native` is needed. Otherwise all visitors share the address of
  the proxy, and the limit for sign-ins hits everybody at once.
- Every claim looks at all active endpoints. This was measured with 50 of them, not with tens of thousands.
- Another node notices new messages by polling, up to 250 ms later. The node that accepted them starts at once.
