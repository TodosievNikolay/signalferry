# SignalFerry

[![CI](https://github.com/TodosievNikolay/signalferry/actions/workflows/ci.yml/badge.svg)](https://github.com/TodosievNikolay/signalferry/actions/workflows/ci.yml)

Webhook delivery as a service: your application sends an event once, SignalFerry brings it to every subscribed
endpoint. It signs the requests, repeats failed ones for about three days, protects you from bad receivers and
records every attempt.

**[Try the live demo](https://signalferry.polandcentral.cloudapp.azure.com)**, no account needed: send a webhook, take the
receiver down, and watch the event arrive after its repair.

Java 25 · Spring Boot 4 · PostgreSQL 18, and nothing else to operate: no Kafka, no Redis.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/overview-dark.png">
  <img src="docs/images/overview-light.png" alt="Overview of the dashboard: deliveries of the last seven days, endpoints with problems and failed deliveries">
</picture>

> **Status: stages 3 and 4 of the [roadmap](ROADMAP.md) are in progress.** The delivery engine, the API, the web
> dashboard and the portal for your customers work and are tested. Nobody runs this in production yet.

## Why not just send an HTTP request?

| Problem | What SignalFerry does |
|---|---|
| Your server crashes after saving the order and before sending the webhook | The event is stored in one transaction before the API answers `202`. A [crash test](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/CrashRecoveryIT.java) kills a node in the middle of its work and checks that nothing is lost |
| The receiver is down | 10 attempts over about three days with jitter; `Retry-After` is respected; failed deliveries can be replayed |
| "Order paid" arrives before "order created" | Events with the same `orderingKey` are sent one after the other, also when attempts fail or a server dies |
| One slow receiver blocks all others | Fair queue: a limit per endpoint and a circuit breaker |
| One customer sends far too much | Limits per tenant, and in the queue tenants take turns |
| Nobody notices that a customer gets nothing any more | An email to your team after a day of failures, and when an endpoint is switched off. The same as a [notice](#notices-for-your-team) in Slack, Discord or a program of yours |
| The history fills the disk | Old messages are deleted, by default after 30 days |
| A customer registers `http://169.254.169.254/` to read your cloud credentials | Addresses are checked when the connection is made, so DNS rebinding does not help either |
| A customer wants the events in Slack, or in the format of some other program | A [template](#a-body-of-your-own) per endpoint, no server in between |
| The receiver cannot tell your requests from fake ones | [Standard Webhooks](https://www.standardwebhooks.com) signatures (HMAC-SHA256), secret rotation with an overlap |
| Your own call to the API times out and you send it again | `Idempotency-Key` |
| GitHub or Stripe sends you a webhook while your server restarts | A [source](#webhooks-from-github-stripe-and-others) takes it, checks its signature, and delivers it like your own events |

## Try it

Needs JDK 25. PostgreSQL starts by itself, Docker is not required.

```bash
./mvnw -q install -DskipTests -DskipITs
./mvnw -q -pl server spring-boot:test-run
```

This starts the [dashboard](http://localhost:8086) and the API ([documentation](http://localhost:8086/docs)) on port
8086, and a demo receiver on port 8087 that prints every webhook and [shows every email](http://localhost:8087/mail)
instead of sending it. The terminal shows the login of a demo account with a week of invented history. The same with
the API only, in a second terminal:

```bash
# 1. a tenant is you, the company that sends webhooks; the key is shown only once
curl -s localhost:8086/admin/tenants -H 'Authorization: Bearer dev-admin-token-not-a-secret' \
     -H 'Content-Type: application/json' -d '{"name": "Acme"}'
KEY=sf_...   # "apiKey" from the answer

# 2. a consumer is one of your customers; "shop-42" is your own id for it
curl -s -X PUT localhost:8086/v1/consumers/shop-42 -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"name": "Shop 42"}'

# 3. where this customer wants to get which events; /flaky fails every second time
curl -s localhost:8086/v1/consumers/shop-42/endpoints -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"url": "http://localhost:8087/flaky", "eventTypes": ["order.*"]}'

# 4. send an event
curl -s localhost:8086/v1/consumers/shop-42/messages -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -H 'Idempotency-Key: order-1' \
     -d '{"eventType": "order.created", "payload": {"orderId": 1, "total": 49.90}}'

# 5. see what happened: one failed attempt, and a second one about five seconds later
curl -s localhost:8086/v1/deliveries -H "Authorization: Bearer $KEY"
```

With Docker: `cp .env.example .env`, fill in the three secrets, `docker compose up`. That takes the finished program; with
`--build` it is made out of the source here. For a server on the internet with https there is a script, see
[docs/SERVER.md](docs/SERVER.md). Sign-up is off by default,
so the operator creates a tenant as above and then a link for its first owner, who invites the others in the dashboard:

```bash
curl -s localhost:8086/admin/tenants/$TENANT_ID/invitations -H "Authorization: Bearer $SIGNALFERRY_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"email": "you@example.com"}'
```

With a mail server (`SIGNALFERRY_SMTP_HOST` and the settings below it in [.env.example](.env.example)) SignalFerry sends
invitations, links for a forgotten password and warnings about endpoints. Without one, people pass on the links from the
dashboard, and the operator creates one for whoever has forgotten the password:

```bash
curl -s localhost:8086/admin/password-resets -H "Authorization: Bearer $SIGNALFERRY_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"email": "you@example.com"}'
```

The same call to `/admin/second-factor-resets` helps somebody who has lost the phone and the recovery codes. Make sure
that it is really this person who asks.

Every tenant may send 100 messages per second (ten times as many at once after a quiet moment), have 1,000 endpoints
and keeps its history for 30 days. [.env.example](.env.example) shows how to change that for everybody. For one tenant,
`GET /admin/tenants` finds its id and shows how many messages it has sent this month. This sets its limits; what is missing
goes back to the default:

```bash
curl -s -X PUT localhost:8086/admin/tenants/$TENANT_ID/limits -H "Authorization: Bearer $SIGNALFERRY_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"messagesPerSecond": 500, "retentionDays": 90}'
```

### Keys that can do less

The key that comes with a new tenant can do everything. Give your applications others, so a stolen one does less harm.
This one can send events and nothing else:

```bash
curl -s localhost:8086/v1/api-keys -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"name": "shop backend", "rights": ["SEND"]}'
```

| Right | |
|---|---|
| `SEND` | Send events, create consumers, describe events for the list |
| `READ` | Read consumers, endpoints, sources, messages with their payloads, deliveries and the usage |
| `ACTIVITY` | Read the [log of changes](#who-has-changed-what), which contains the email addresses of your team |
| `PORTAL` | Create links into the [portal](#portal-for-your-customers), and end the access |
| `MANAGE` | Add, change and delete endpoints and sources, send again, delete consumers, turn notices on and off |

Only a key without `rights` can create and revoke keys. The [API documentation](https://signalferry.polandcentral.cloudapp.azure.com/docs)
says for every call what it does, which right it needs and which errors it can answer with. Your own installation has it at
`/docs`.

### Who has changed what

An endpoint has a new address since Tuesday, and nobody knows why? The page *Activity* in the dashboard shows who has
changed it, what it was before, and everything else that was done to settings and access: consumers, endpoints, signing
secrets, events, API keys, the team, limits. "Who" is a person of your team, an API key, a customer in the portal, the
operator, or SignalFerry itself when it switches off an endpoint that keeps failing.

```bash
curl -s "localhost:8086/v1/activity?consumer=shop-42" -H "Authorization: Bearer $KEY"
```

Entries stay for a year (`SIGNALFERRY_ACTIVITY_DAYS`), also those about things that were deleted. Sending events, reading
and signing in are not in the log.

### Notices for your team

SignalFerry can tell you with a webhook when an endpoint of a customer breaks. Turning this on creates one more consumer, and
this consumer is you:

```bash
curl -s -X PUT localhost:8086/v1/notices -H "Authorization: Bearer $KEY"
CONSUMER=signalferry-notices-...   # "consumer" from the answer
curl -s localhost:8086/v1/consumers/$CONSUMER/endpoints -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"url": "https://ops.example.com/signalferry"}'
```

The page *Notices* in the dashboard does the same with two forms. There the address of a channel in Slack or Discord is
enough, and the notices arrive as readable text.

| Event | |
|---|---|
| `signalferry.endpoint.failing` | Endpoints have been failing for a day |
| `signalferry.endpoint.disabled` | SignalFerry has switched them off |
| `signalferry.endpoint.recovered` | They work again |
| `signalferry.usage.high`, `signalferry.usage.used_up` | 80% or all messages of the month are used up |

Endpoints often break together, for example when many customers share a provider. So the news is collected: one notice names
all of them, and the next one comes after ten minutes at the earliest.

```json
{
  "type": "signalferry.endpoint.disabled",
  "timestamp": "2026-02-04T09:30:12Z",
  "data": {
    "text": "2 endpoints at hooks.example.com were switched off. New events are not kept for them until …",
    "link": "https://signalferry.example.com/app/problems",
    "endpoints": [
      { "consumer": "shop-42", "endpointId": "019c12f7-…", "url": "https://hooks.example.com/42", "reason": "the receiver answered 410 Gone" },
      { "consumer": "shop-23", "endpointId": "019c12f8-…", "url": "https://hooks.example.com/23", "reason": "the receiver answered 410 Gone" }
    ]
  }
}
```

`text` is for people and `link` leads to a page of the dashboard; the rest is for programs. More than 100 endpoints become
several notices. Notices are signed and repeated like your own events and do not count as messages.

### Plans for paying customers

Do other companies sign up at your installation? With `SPRING_PROFILES_ACTIVE=hosted` every tenant has a plan, and new ones
start with the first:

| | Free | Pro |
|---|---|---|
| Messages in a calendar month (UTC) | 50,000 | 500,000 |
| After that | refused with 402 | still accepted |
| Messages per second · endpoints · history | 10 · 50 · 7 days | 100 · 5,000 · 30 days |

These are examples. Names, prices and numbers are in
[application-hosted.yml](server/src/main/resources/application-hosted.yml). A page in the dashboard shows the usage and all
plans, and the owners get an email at 80% and at 100%. SignalFerry does not collect money yet: people write to
`SIGNALFERRY_CONTACT`, and you change the plan:

```bash
curl -s -X PUT localhost:8086/admin/tenants/$TENANT_ID/plan -H "Authorization: Bearer $SIGNALFERRY_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"plan": "pro"}'
```

A smaller plan can have a shorter history. Then older messages are deleted within minutes, and they cannot be restored.
Limits that you have set for one tenant come before those of its plan.

### Replacing the master key

The master key encrypts signing secrets, the headers of endpoints, waiting emails and the secrets of second factors. You can
replace it while everything keeps running. Create a new one with `openssl rand -base64 32` and restart your nodes one after
the other with these settings. Finish each step on all nodes before the next one:

| Step | `SIGNALFERRY_MASTER_KEY` | `SIGNALFERRY_OTHER_MASTER_KEYS` | |
|---|---|---|---|
| 1 | old key | new key | Every node learns to read the new key. With a single node you can skip this step |
| 2 | new key | old key | The new key encrypts from now on, and a job encrypts everything again that needs the old one |
| 3 | new key | empty | As soon as `waiting` is 0 in the answer below |

```bash
curl -s localhost:8086/admin/master-keys -H "Authorization: Bearer $SIGNALFERRY_ADMIN_TOKEN"
```

Keep the old key in a safe place for as long as you keep backups from that time. A server without a key that the
database needs does not start and tells you the id of the key. A [test](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/MasterKeyRotationIT.java)
goes through these steps while messages keep coming.

### Backups

[scripts/backup.sh](scripts/backup.sh) writes a backup into `backups` while everything keeps running, reads it once to be
sure that it is complete, and deletes backups after 14 days. Run it every day, for example with cron:

```
0 3 * * * /opt/signalferry/scripts/backup.sh
```

[Another computer should fetch them every day](docs/SERVER.md#backups-on-another-computer), because a backup on the same
server is lost together with it. Protect the files: they contain the payloads of your customers. Keep the master key
somewhere else. Without it, nobody can use the signing secrets in a backup, and neither can you.

Restoring is a matter of seconds or minutes, and the database that is there now stays under another name:

```bash
docker compose stop signalferry     # on a new computer: docker compose up -d --wait postgres
scripts/restore.sh backups/signalferry-2026-12-24T03-00-00Z.dump
docker compose up -d
```

Afterwards everything is as it was at the time of the backup. So:

- **Send all messages since then again, with the same `Idempotency-Key`.** Messages that are in the backup are recognised.
  Others may arrive a second time with a new `webhook-id`.
- Deliveries that were waiting at that time are sent. If they had arrived in the meantime, they arrive twice with the
  same `webhook-id`.
- API keys that were revoked since then work again, removed members are back, and passwords, roles and second factors are
  the old ones. Repeat what matters.
- Everybody has to sign in again, and links for a new password do not work any more.

A [test](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/BackupIT.java) loses the whole database and starts
again from a backup on another server. With 500,000 messages of half a kilobyte, a backup took 13 s and 167 MB, and
restoring it 22 s, on the desktop computer of the [numbers below](#numbers).

## Dashboard

- Overview of a day or a week: what was delivered, what is still being retried, what failed for good
- Every delivery with every attempt and the answer of the receiver; one click sends it again
- Test event for a new endpoint, also with the example of a real event; the page follows the attempts live
- Pause endpoints, replace signing secrets, replay everything that failed during an outage
- Conditions for the content of events, with a preview that shows which of the last ones would be sent
- Templates for the body, with a preview that shows a real event while you type
- Addresses for the webhooks of GitHub, Stripe and others, and why the last one was refused
- A list of your events with descriptions and examples, from which customers choose
- API keys that can do only what an application needs, and when each of them was last used
- Who has changed what: the team, API keys, customers in the portal, or SignalFerry itself
- Invitations, and a team with three roles: owners, editors, and viewers who can only look
- A second factor for signing in: codes from any authenticator app, and recovery codes for a lost phone. An owner can
  require it from the whole team
- Emails when an endpoint keeps failing and when it is switched off, never more than one per hour
- The same news at once in a channel of Slack or Discord, or at a server of yours
- How many messages you have sent this month, and how many you may send
- Light and dark, works on a phone and without JavaScript

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/delivery-dark.png">
  <img src="docs/images/delivery-light.png" alt="A delivery with its attempts and the answers of the receiver">
</picture>

## Portal for your customers

Your customers add their endpoints themselves, see what has arrived and what has not, and send it again. They need no
account: put a button into your application, and when somebody clicks on it, create a link and redirect to it.

```java
PortalLink link = ferry.createPortalLink("shop-42", "https://app.example.com/settings"); // where "Go back" leads
response.sendRedirect(link.url());
```

Without Java it is `POST /v1/consumers/shop-42/portal-links`. A link works for 10 minutes, or up to 7 days if you want to
send it to somebody. Your team can create one by hand on the page of the consumer.

- The portal shows your name and only the data of this one customer
- They choose the events of an endpoint from your list, with a description and an example of each
- **Check in your application who may open it:** whoever has the link can change the endpoints of this customer
- `DELETE` on the same address ends all links and signs everybody out
- One customer can have 20 endpoints, see `signalferry.portal` in [application.yml](server/src/main/resources/application.yml)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/portal-dark.png">
  <img src="docs/images/portal-light.png" alt="The portal of a customer: its endpoints with their state and what was delivered in the last 24 hours">
</picture>

## A list of your events

Without a list, your customers have to know the names of your events and type them. Describe the events in the dashboard, or
let your application do it every time it starts:

```java
ferry.putEventType("order.created", "A customer has placed an order.", """
        {"orderId": 4711, "total": 49.90}"""); // invented, because every customer can see it
```

Or `PUT /v1/event-types/order.created`. The list describes and does not restrict: an event that is missing in it is
delivered as well, and the dashboard tells you about it.

Your customers can send the examples to their own endpoints to see whether their program understands them.

## Sending from Java

The `client` module has no dependencies and works with Java 17 or newer. The payload is JSON text from the library that
you use anyway:

```java
SignalFerryClient ferry = SignalFerryClient.create("https://hooks.example.com", apiKey); // one for all threads

ferry.putConsumer("shop-42", "Shop 42");
ferry.createEndpoint("shop-42", "https://shop.example.com/hooks", "", List.of("order.*"));

ferry.send("shop-42", Message.of("order.created", json).withKey("order-17-created"));
```

- **A failed call is repeated** for up to 30 seconds, with growing pauses, and the client waits when you are over your
  limit. Only calls that cannot do anything twice are repeated: a message always has an idempotency key, but a new
  endpoint has none, so after a lost answer the client does not guess.
- **Two exceptions for two situations:** `RefusedException` means that something in the request is wrong.
  `UnavailableException` means that there was no answer; send the message again later with the same key.
- **Several nodes without a load balancer:** `SignalFerryClient.builder(apiKey, "https://a…", "https://b…")` goes to the
  next one if one does not answer. The [crash test](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/CrashRecoveryIT.java)
  uses this.

Choose a key that belongs to the event, not a random one. If your application crashes between saving the order and
sending the message, it can simply send it again. It still has to know that there is something to send, so store that
together with the order.

The library also manages endpoints, reads deliveries, sends them again and creates links into the portal. It is not on Maven Central yet;
`./mvnw install -pl client -am -DskipTests` puts `io.github.todosievnikolay.signalferry:signalferry-client` into your
local repository.

## Sending from TypeScript

[`client-ts`](client-ts) has no dependencies either and follows the same rules: what is repeated, for how long, and which
errors there are. It needs Node 22.12 or newer, and works from JavaScript too.

```ts
const ferry = new SignalFerryClient({ address: "https://hooks.example.com", apiKey }); // one for the whole application

await ferry.putConsumer("shop-42", "Shop 42");
await ferry.createEndpoint("shop-42", { url: "https://shop.example.com/hooks", eventTypes: ["order.*"] });

await ferry.send("shop-42", { eventType: "order.created", payload: order, key: "order-17-created" });
```

It is not on npm yet. `npm ci && npm pack` in `client-ts` makes a file that `npm install` accepts.

## Events in order

Events are sent at the same time, so they can overtake each other, above all when an attempt fails. If the order matters,
give the events that belong together the same ordering key:

```java
ferry.send("shop-42", Message.of("order.created", json).withKey("order-17-created").withOrderingKey("order-17"));
```

In TypeScript and in the API the field is called `orderingKey`. An endpoint gets the next event of `order-17` only when it has
accepted the one before. Everything else is not affected: other orders, other endpoints and events without a key.

- **Choose a small key,** the order and not the customer. While an event is repeated, the later ones with the same key wait.
- **After the last attempt the next event is sent,** so one event can hold up its line for about three days. If you know that it
  will never be accepted, skip it: with a button in the dashboard or with `POST /v1/deliveries/{id}/skip`.
- **Send one after the other.** The order is the one in which SignalFerry has stored the events, so wait for the answer
  before you send the next one.
- Receivers still have to recognise an event that comes twice, by its `webhook-id`.
- Several nodes? Update all of them before you use the first ordering key. Older versions do not know that events can wait.

Tests check this with eight workers on a few lines, and with [two servers of which one is killed](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/OrderRecoveryIT.java)
while every tenth attempt fails.

## Only events with the right content

An endpoint chooses events by their type, for example `order.*`. With conditions it chooses them by their content too: only
orders from Poland, only amounts over 100, or from GitHub only the builds of `main` that have failed.

```bash
# both have to be true; an empty list removes them
curl -s -X PATCH localhost:8086/v1/consumers/shop-42/endpoints/$ENDPOINT -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"conditions": [
       {"field": "data.customer.country", "operator": "EQUALS", "values": ["PL", "DE"]},
       {"field": "data.total", "operator": "GREATER_THAN", "values": ["100"]}]}'
```

| Operator | True if the event has |
|---|---|
| `EQUALS` | one of the values |
| `NOT_EQUALS` | none of the values; also if the field is missing |
| `CONTAINS`, `STARTS_WITH` | a text with one of the values in it, or at its beginning |
| `GREATER_THAN`, `AT_LEAST`, `LESS_THAN`, `AT_MOST` | a number like that; a text such as `"49.90"` counts as a number |
| `EXISTS`, `MISSING` | the field, or not; `null` counts as missing |

Fields are written as in a [template](#a-body-of-your-own). `data.items.*.sku` stands for every element of a list, and it is
enough if one of them fits. Large and small letters are not the same.

The page of the endpoint has a form for this, also in the portal. While you type, it shows which of the last ten events would
be sent, and what is in the way of the others.

- **Every condition has to be true.** For "or" inside of one field, give it several values. For anything else, add another
  endpoint with the same URL. An event that fits both arrives twice, with the same `webhook-id`.
- **What is not sent now is not sent later,** even if you change the conditions. The answer to a message says how many
  endpoints get it.
- A message counts for your plan, even if no endpoint wants it.
- Tests are always sent, whatever the conditions are.
- Several nodes? Update all of them before you save the first condition. Older versions send every event.

## A body of your own

Slack, Discord and many other programs accept webhooks, but only in their own format. Give such an endpoint a template: the
JSON that it should get, with placeholders for what comes from the event.

```json
{
  "text": "Order {{ data.id }}: {{ data.total }} {{ data.currency ?? 'EUR' }}",
  "items": "{{ data.items.*.name }}",
  "key": "{{ id }}"
}
```

| | |
|---|---|
| `{{ data.total }}` | A value from the event. Alone between the quotation marks it keeps its type: a number stays a number, a list stays a list |
| `{{ data.items.0.name }}` | From the first element of a list |
| `{{ data.items.*.name }}` | From every element. Inside of a text there are commas between them |
| `{{ data.'first name' }}` | A name with spaces or dots |
| `{{ data.note ?? 'none' }}` | What to use if the event does not have it: a text or another value |
| `{{ type }}`, `{{ timestamp }}`, `{{ id }}`, `{{ test }}` | What has happened, when, the `webhook-id`, and whether it is only a test |

Write it on the page of the endpoint, where Slack and Discord have a template to start with and a preview shows the result.
Your customers can do the same in the portal. In the API it is the field `template` of an endpoint:

```bash
# null instead of the template removes it
curl -s -X PATCH localhost:8086/v1/consumers/shop-42/endpoints/$ENDPOINT -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"template": {"text": "Order {{ data.id }} is paid"}}'
```

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/template-dark.png">
  <img src="docs/images/template-light.png" alt="The page of a template: the JSON with placeholders, a real event, and what the receiver gets">
</picture>

- **One template per endpoint.** If some events need a different one, add another endpoint with the same URL and choose these
  events there.
- **A corrected template helps at once,** also for events that are still being repeated. If a template makes no body out of an
  event, nothing is sent, and it does not count against the endpoint.
- **Tests look like real events** unless the template contains `{{ test }}`.
- The signature covers the body that is really sent. `verifyWebhook` of the TypeScript library also reads the event, so there
  the template has to keep `type` and `timestamp`.
- The template for Discord works with a real channel. The one for Slack follows the documentation, but nobody has tried it yet.
  Both have limits for the length of a message, and SignalFerry does not shorten anything.
- Several nodes? Update all of them before you save the first template. Older versions send the usual body.

### Headers of your own

Some receivers do not check signatures. They want to see a key, for example in the header `Authorization`. Give the endpoint
this header, and every request carries it. Together with a template, SignalFerry can call most APIs that accept JSON with
`POST`.

```bash
# a value adds or replaces a header, null removes it, and the others stay
curl -s -X PATCH localhost:8086/v1/consumers/shop-42/endpoints/$ENDPOINT -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"headers": {"Authorization": "Bearer 7d5f1c", "X-Shop": "42"}}'
```

The page of the endpoint has a form for this, also in the portal.

- **The values are secrets.** They are encrypted, and nobody can read them again, not even you: the API and the pages show only
  the names, in `headerNames`. If a receiver repeats a value in its answer, the log has `…` in its place.
- **They belong to one URL.** With a new URL, the API wants their values again, and the form removes them. Otherwise somebody
  who may change the URL could send them to a server of their own and read them there.
- An endpoint can have 10 of them with up to 2,000 characters each. The headers of the signature, of the connection and of the
  body, such as `Host` and `Content-Type`, cannot be changed.
- Several nodes? Update all of them before you save the first header. Older versions send the request without it.

## Webhooks from GitHub, Stripe and others

Other services send webhooks to you, and not all of them are patient: GitHub sends every event only once. Give them the
address of a *source*. It checks their signature and stores the event, and from there it is an event like your own, with
retries, the log of deliveries, templates and everything else. Your server has to know only one signature, that of
SignalFerry.

```bash
curl -s localhost:8086/v1/consumers/shop-42/sources -H "Authorization: Bearer $KEY" \
     -H 'Content-Type: application/json' -d '{"name": "github", "sender": "GITHUB"}'
```

The answer contains the address and the secret for the settings of GitHub. On the page of the consumer the button is *Add a
source*, and there the page also says where to enter them.

| `sender` | Its secret | Name of an event |
|---|---|---|
| `GITHUB` | SignalFerry creates it, you enter it at GitHub | `github.push`, `github.pull_request.opened` |
| `STRIPE` | Stripe shows it when it knows the address, you enter it here | `stripe.invoice.paid` |
| `SHOPIFY` | The same | `shopify.orders.create` |
| `STANDARD_WEBHOOKS` | The same. For all services with headers like `webhook-signature` or `svix-signature` | From the field `type` |
| `OTHER` | It is the end of the address, for programs that cannot sign | From the field `type` or `event` |

The names begin with the name of the source, here `github` and so on. An endpoint gets everything from a source with
`github.*`, and one without a choice gets it anyway.

- **A repeated event is delivered once.** It is recognised by the id that the sender gives it. A program of the kind `OTHER`
  can send an `Idempotency-Key`; without it every request is a new event.
- **What is refused is not lost silently.** The page of the source shows the reason: a wrong signature, a form instead of JSON,
  or no messages left in this month. Without the right signature nothing is stored and nothing counts towards your limits.
- Only the body is passed on, not the headers of the sender. It becomes `data` in the usual body, and with the template
  `"{{ data }}"` the endpoint gets the same JSON that the sender has sent.
- A request can have 256 KB. That is enough for nearly everything, but a push to GitHub with very many commits can be larger.
- The signatures follow the documentation of the services, and that of GitHub is tested with its official example. Nobody has
  connected a real account of Stripe or Shopify yet.
- Several nodes? Update all of them before you create the first source.

## Receiving webhooks

The `signature` module has no dependencies and works with Java 17 or newer:

```java
WebhookVerifier verifier = new WebhookVerifier(SigningSecret.parse("whsec_..."));
verifier.verify(webhookId, webhookTimestamp, webhookSignature, rawBody); // throws if the request is not genuine
```

The same in TypeScript, where you get the content only after the check:

```ts
const { id, type, data } = await verifyWebhook({ secret: "whsec_...", headers: request.headers, body: rawBody });
```

Any other [Standard Webhooks library](https://github.com/standard-webhooks/standard-webhooks) works too. A webhook can
arrive twice and in a different order, so remember the `webhook-id` values you have handled.

**A test can look like a real event.** Somebody presses "Send test event", and an invented `order.paid` arrives with a
genuine signature. Its body contains `"test": true`, so check that before you ship anything. In TypeScript it is `test` in
the result of `verifyWebhook`.

## Numbers

One node, with clients, server, PostgreSQL and receiver all on the same desktop computer (16 threads, Windows 11),
50 endpoints, a receiver that needs 20 ms, `fsync` on:

| | |
|---|---|
| Full speed | 1,500 to 3,400 messages/s delivered |
| The same with ordering keys, 5,000 different ones | 1,400 to 2,300 messages/s delivered |
| The same with a template for every endpoint | 2,000 to 2,700 messages/s delivered |
| Steady 200/s, from the API call to the arrival | p50 5 to 16 ms · p95 9 to 88 ms · p99 10 to 120 ms |
| Deleting old messages at the same time | 8,000 to 18,000 messages/s, deliveries can get slower: p99 up to 318 ms |

The range of twelve runs (six with ordering keys, two with templates, nine with deleting) of [`Benchmark`](e2e/src/main/java/io/github/todosievnikolay/signalferry/e2e/Benchmark.java);
one and the same version varies that much, also because other programs were running. Repeat it with `./mvnw -pl e2e exec:java`. It says nothing about a real
network or a long backlog.

## Tests

```bash
./mvnw verify    # unit tests, integration tests with a real PostgreSQL, crash test
```

The test of the backup needs the programs of PostgreSQL 18 (`pg_dump`), and the test of the TypeScript library against the
real server needs Node 22.18 or newer. They are skipped without them. The other tests of this library run with `npm ci` and
`npm test` in `client-ts`.

## More

- [Architecture and decisions](docs/ARCHITECTURE.md), including a JDK bug found with the benchmark
- [Roadmap](ROADMAP.md)

## Licence

None has been chosen yet, so all rights are reserved. You are welcome to read the code.
