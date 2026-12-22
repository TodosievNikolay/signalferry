# SignalFerry

[![CI](https://github.com/TodosievNikolay/signalferry/actions/workflows/ci.yml/badge.svg)](https://github.com/TodosievNikolay/signalferry/actions/workflows/ci.yml)

Webhook delivery as a service: your application sends an event once, SignalFerry brings it to every subscribed
endpoint. It signs the requests, repeats failed ones for about three days, protects you from bad receivers and
records every attempt.

Java 25 · Spring Boot 4 · PostgreSQL 18, and nothing else to operate: no Kafka, no Redis.

> **Status: stage 1 of the [roadmap](ROADMAP.md).** The delivery engine and the API work and are tested. There is no
> web dashboard yet, and nobody runs this in production.

## Why not just send an HTTP request?

| Problem | What SignalFerry does |
|---|---|
| Your server crashes after saving the order and before sending the webhook | The event is stored in one transaction before the API answers `202`. A [crash test](e2e/src/test/java/io/github/todosievnikolay/signalferry/e2e/CrashRecoveryIT.java) kills a node in the middle of its work and checks that nothing is lost |
| The receiver is down | 10 attempts over about three days with jitter; `Retry-After` is respected; failed deliveries can be replayed |
| One slow receiver blocks all others | Fair queue: a limit per endpoint and a circuit breaker |
| A customer registers `http://169.254.169.254/` to read your cloud credentials | Addresses are checked when the connection is made, so DNS rebinding does not help either |
| The receiver cannot tell your requests from fake ones | [Standard Webhooks](https://www.standardwebhooks.com) signatures (HMAC-SHA256), secret rotation with an overlap |
| Your own call to the API times out and you send it again | `Idempotency-Key` |

## Try it

Needs JDK 25. PostgreSQL starts by itself, Docker is not required.

```bash
./mvnw -q install -DskipTests -DskipITs
./mvnw -q -pl server spring-boot:test-run
```

This starts the API on port 8086 ([documentation](http://localhost:8086/docs)) and a demo receiver on port 8087 that
prints every webhook. In a second terminal:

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

With Docker: `cp .env.example .env`, fill in the three secrets, `docker compose up --build`.

## Receiving webhooks

The `signature` module has no dependencies and works with Java 17 or newer:

```java
WebhookVerifier verifier = new WebhookVerifier(SigningSecret.parse("whsec_..."));
verifier.verify(webhookId, webhookTimestamp, webhookSignature, rawBody); // throws if the request is not genuine
```

Any other [Standard Webhooks library](https://github.com/standard-webhooks/standard-webhooks) works too. A webhook can
arrive twice and in a different order, so remember the `webhook-id` values you have handled.

## Numbers

One node, with clients, server, PostgreSQL and receiver all on the same desktop computer (16 threads, Windows 11),
50 endpoints, a receiver that needs 20 ms, `fsync` on:

| | |
|---|---|
| Full speed | about 3,100 messages/s accepted and delivered |
| Steady 200/s, from the API call to the arrival | p50 7 ms · p95 30 ms · p99 111 ms |

A single run of [`Benchmark`](e2e/src/main/java/io/github/todosievnikolay/signalferry/e2e/Benchmark.java); repeat it
with `./mvnw -pl e2e exec:java`. It says nothing about a real network or a long backlog.

## Tests

```bash
./mvnw verify    # unit tests, integration tests with a real PostgreSQL, crash test
```

## More

- [Architecture and decisions](docs/ARCHITECTURE.md), including a JDK bug found with the benchmark
- [Roadmap](ROADMAP.md)

## Licence

None has been chosen yet, so all rights are reserved. You are welcome to read the code.
