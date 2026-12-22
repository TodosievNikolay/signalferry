# Roadmap

## Stage 1: delivery engine (done)

API for tenants, keys, consumers, endpoints and messages · queue in PostgreSQL · signatures and secret rotation ·
retries, circuit breaker, automatic switch-off · SSRF protection · delivery log and replay · metrics · crash test

## Stage 2: something to look at

- Web dashboard: endpoints, deliveries, attempts, replay with one click
- User accounts and login for the dashboard
- "Send a test event" for a new endpoint

## Stage 3: ready for strangers

- Deleting old messages (today the database only grows) and partitioning of the large tables
- Limits per tenant: messages per second, endpoints, payload size
- Email to the customer before an endpoint is switched off
- Rotation of the master key
- Load test over a real network, a backup that has been restored at least once

## Stage 4: earning money

- Hosted version with a free and a paid plan, billing through a payment provider
- Portal that customers of a tenant can embed: they manage their endpoints themselves
- Client libraries for sending: Java first, then TypeScript

## Ideas without a date

Strict order per key · payload transformation · other targets than HTTP (SQS, Pub/Sub) · receiving webhooks
