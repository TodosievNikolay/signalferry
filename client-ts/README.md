# SignalFerry for TypeScript and JavaScript

Sends webhooks through [SignalFerry](https://github.com/TodosievNikolay/signalferry) and checks the signatures of received
ones. No dependencies, Node 22.12 or newer.

## Sending

```ts
import { RefusedError, SignalFerryClient } from "signalferry";

const ferry = new SignalFerryClient({
  address: "https://hooks.example.com",
  apiKey: process.env.SIGNALFERRY_API_KEY!, // for your server only, never for a web page
});

await ferry.putConsumer("shop-42", "Shop 42");
const { secret } = await ferry.createEndpoint("shop-42", {
  url: "https://shop.example.com/hooks",
  eventTypes: ["order.*"],
}); // the receiver needs the secret, and it is shown only once

await ferry.send("shop-42", { eventType: "order.created", payload: order, key: "order-17-created" });
```

**Does the order matter?** Give events that belong together the same `orderingKey`, for example `order-17`. An endpoint gets
the next one only when it has accepted the one before.

**Does the receiver want only some events?** With `conditions` it gets those with the right content:

```ts
await ferry.updateEndpoint("shop-42", endpoint.id, {
  conditions: [{ field: "data.total", operator: "GREATER_THAN", values: ["100"] }],
});
```

[All operators](https://github.com/TodosievNikolay/signalferry#only-events-with-the-right-content). They replace the ones
before, and `conditions: []` removes them.

**Does the receiver expect another body?** With a `template` it gets that instead of the usual event:

```ts
await ferry.createEndpoint("shop-42", {
  url: "https://hooks.slack.com/services/…",
  template: { text: "Order {{ data.id }}: {{ data.total }} {{ data.currency }}" },
});
```

[All placeholders](https://github.com/TodosievNikolay/signalferry#a-body-of-your-own). `updateEndpoint` with
`template: null` removes it.

**Does the receiver want to see a key?** With `headers: { Authorization: "Bearer …" }` every request carries it. Nobody can
read the value again. `updateEndpoint` with `headers: { Authorization: null }` removes it and leaves the others.

**The key belongs to the event.** With the same key a message is delivered only once, so your application can send it again
after a crash. Without one, the library makes up a random key, which protects only the repetitions within one call.

**A failed call is repeated** for up to 30 seconds (`retryForMs`), but only if this cannot do anything twice. After that
there are two errors for two situations:

| | |
|---|---|
| `RefusedError` | Something in the request is wrong, see `status` and `errors`. It would fail again |
| `UnavailableError` | There was no answer. Send the message again later with the same key |

**Lists** load page after page while you read them:

```ts
for await (const delivery of ferry.deliveries({ status: "FAILED" })) {
  console.log(delivery.eventType, delivery.lastError);
}
```

**Several nodes without a load balancer:** `address` can be a list. If a node does not answer, the next one is asked.

**A list of your events** lets customers choose in the portal instead of typing names. Your application can write it every
time it starts:

```ts
await ferry.putEventType("order.created", {
  description: "A customer has placed an order.",
  example: { orderId: 4711, total: 49.9 }, // invented, because every customer can see it
});
```

`createPortalLink` lets a customer into the portal, where it manages its endpoints itself. Check first that the person may
do that.

## Receiving

```ts
import express from "express";
import { verifyWebhook, WebhookVerificationError } from "signalferry/webhook";

app.post("/hooks", express.raw({ type: "application/json" }), async (request, response) => {
  try {
    const { id, type, test, data } = await verifyWebhook({ secret, headers: request.headers, body: request.body });
    // the same webhook can arrive twice: skip an id that you have handled
    // with test, the data is invented: somebody has pressed "Send test event"
    response.sendStatus(204);
  } catch (error) {
    response.sendStatus(error instanceof WebhookVerificationError ? 400 : 500);
  }
});
```

If the endpoint has a template, it must keep `type` and `timestamp`, or `verifyWebhook` rejects a genuine webhook.

The signature covers the exact bytes, so give it the raw body and not the parsed one. In handlers with a web `Request`, that
is `await request.text()`.

## Working on it

```bash
npm ci
npm test
```

`npm pack` builds the package. The scenario against a real server is `test/live.ts`; `./mvnw verify` in the main folder
starts it.
