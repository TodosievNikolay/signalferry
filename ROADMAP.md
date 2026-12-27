# Roadmap

## Stage 1: delivery engine (done)

API for tenants, keys, consumers, endpoints and messages · queue in PostgreSQL · signatures and secret rotation ·
retries, circuit breaker, automatic switch-off · SSRF protection · delivery log and replay · metrics · crash test

## Stage 2: something to look at (done)

Web dashboard: overview, consumers, endpoints, deliveries with every attempt, replay with one click · accounts, sign-in,
invitations · test events

## Stage 3: ready for strangers (in progress)

Done:

- Deleting old messages, with a retention per tenant. Partitioning is not needed yet, see
  [the measurement](docs/ARCHITECTURE.md#old-messages-are-deleted-row-by-row-without-partitions)
- Limits per tenant: messages per second, endpoints, payload size, share of the queue
- Email: warnings about endpoints, invitations, password reset, confirmation of addresses
- Roles in a team, and a second factor for signing in that an owner can require from everybody
- [API keys with rights](README.md#keys-that-can-do-less), so an application gets only what it needs
- [Log of changes](README.md#who-has-changed-what): who has changed what, in the dashboard and in the API
- Replacing the master key while everything keeps running
- Backups, copies of them on another computer, and a test that loses the database and restores it

Next:

- Load test over a real network

## Stage 4: earning money (in progress)

Done:

- Client libraries for [Java](README.md#sending-from-java) and [TypeScript](README.md#sending-from-typescript); they are not
  on Maven Central and npm yet
- [Portal](README.md#portal-for-your-customers) where the customers of a tenant manage their endpoints themselves
- [List of events](README.md#a-list-of-your-events) with descriptions and examples, from which customers choose, and which they can send as a test
- [Plans](README.md#plans-for-paying-customers) with a number of messages per month, a page that shows the usage, and emails before
  nothing is left
- [Setup of a server](docs/SERVER.md) with one command, updates with another one, and a start page where everybody can
  [try it out](docs/SERVER.md#a-start-page-to-show-it-to-people)
- [Events in order](README.md#events-in-order): the ones with the same key are sent one after the other
- [Conditions](README.md#only-events-with-the-right-content) for the content of events, for example only orders from one country
- [Templates](README.md#a-body-of-your-own) that turn an event into what the receiver expects, for example a message in Slack
- [Headers](README.md#headers-of-your-own) with the key that a receiver wants to see
- [Sources](README.md#webhooks-from-github-stripe-and-others) that receive the webhooks of GitHub, Stripe and others and pass
  them on
- [Notices](README.md#notices-for-your-team) about broken endpoints and the usage, as webhooks or in Slack and Discord; an
  outage that many customers share is one notice

Next:

- Billing through a payment provider

## Ideas without a date

Other targets than HTTP (SQS, Pub/Sub)
