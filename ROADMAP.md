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
- Roles in a team, and a second factor for signing in
- Replacing the master key while everything keeps running
- Backups, and a test that loses the database and restores it

Next:

- Load test over a real network

## Stage 4: earning money (in progress)

Done:

- [Client library for Java](README.md#sending-from-java); it is not on Maven Central yet
- [Portal](README.md#portal-for-your-customers) where the customers of a tenant manage their endpoints themselves

Next:

- Hosted version with a free and a paid plan, billing through a payment provider
- A list of event types, so that customers can choose in the portal and do not have to type them
- Client library for TypeScript

## Ideas without a date

Strict order per key · payload transformation · other targets than HTTP (SQS, Pub/Sub) · receiving webhooks
