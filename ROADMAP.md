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

Next:

- Rotation of the master key, which also encrypts waiting emails and the secrets of the second factor
- Load test over a real network, a backup that has been restored at least once

## Stage 4: earning money

- Hosted version with a free and a paid plan, billing through a payment provider
- Portal that customers of a tenant can embed: they manage their endpoints themselves
- Client libraries for sending: Java first, then TypeScript

## Ideas without a date

Strict order per key · payload transformation · other targets than HTTP (SQS, Pub/Sub) · receiving webhooks
