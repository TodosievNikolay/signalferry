// The library against a real server, so the two cannot drift apart. TypeScriptClientIT in the server module starts it.
import assert from "node:assert/strict";
import { createServer, type IncomingHttpHeaders } from "node:http";
import type { AddressInfo } from "node:net";
import { after, before, beforeEach, test } from "node:test";
import { type Delivery, type DeliveryDetails, RefusedError, SignalFerryClient } from "../src/index.ts";
import { verifyWebhook } from "../src/webhook.ts";

const address = process.env.SIGNALFERRY_URL!;
const adminToken = process.env.SIGNALFERRY_ADMIN_TOKEN!;

const received: { headers: IncomingHttpHeaders; body: Buffer }[] = [];
const receiver = createServer(async (request, response) => {
  received.push({ headers: request.headers, body: Buffer.concat(await request.toArray()) });
  response.writeHead(204).end();
});
let url: string;
let tenantId: string;
let ferry: SignalFerryClient;

before(async () => {
  await new Promise<void>((resolve) => receiver.listen(0, "127.0.0.1", resolve));
  url = `http://127.0.0.1:${(receiver.address() as AddressInfo).port}/hook`;
});

after(() => {
  receiver.closeAllConnections();
  receiver.close();
});

async function admin(method: string, path: string, body: object): Promise<{ id: string; apiKey: string }> {
  const response = await fetch(`${address}/admin/tenants${path}`, {
    method, body: JSON.stringify(body),
    headers: { Authorization: `Bearer ${adminToken}`, "Content-Type": "application/json" },
  });
  assert(response.ok, `${response.status}`);
  return await response.json() as { id: string; apiKey: string };
}

beforeEach(async () => {
  received.length = 0;
  const tenant = await admin("POST", "", { name: "Acme" });
  tenantId = tenant.id;
  ferry = new SignalFerryClient({ address, apiKey: tenant.apiKey });
  await ferry.putConsumer("shop-1", "Shop 1");
});

async function collect<T>(items: AsyncIterable<T>): Promise<T[]> {
  const result: T[] = [];
  for await (const item of items) {
    result.push(item);
  }
  return result;
}

async function only(deliveries: AsyncIterable<Delivery>): Promise<Delivery> {
  const all = await collect(deliveries);
  assert.equal(all.length, 1);
  return all[0]!;
}

async function awaitDelivery(id: string): Promise<DeliveryDetails> {
  const deadline = Date.now() + 8_000;
  while (true) {
    const details = await ferry.delivery(id);
    if (details.delivery.status !== "PENDING") {
      return details;
    }
    assert(Date.now() < deadline, "the delivery is finished in time");
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
}

async function refused(status: number, call: Promise<unknown>): Promise<RefusedError> {
  const error = await call.then(() => assert.fail(`${status} expected`), (e: unknown) => e);
  assert(error instanceof RefusedError, String(error));
  assert.equal(error.status, status, error.message);
  return error;
}

test("a message arrives unchanged and only once", async () => {
  const { endpoint, secret } = await ferry.createEndpoint("shop-1", { url, eventTypes: ["order.*"] });
  const message = { eventType: "order.created", payload: { total: 49.9, text: 'é 😀 "\\\n\u2028' }, key: "order-17-created" };

  const first = await ferry.send("shop-1", message);
  const second = await ferry.send("shop-1", message);

  assert.deepEqual(first, { id: first.id, deliveries: 1, replayed: false });
  assert.deepEqual(second, { ...first, replayed: true });
  const { delivery, attempts } = await awaitDelivery((await only(ferry.deliveries({ messageId: first.id }))).id);
  assert.equal(delivery.status, "SUCCEEDED");
  assert.equal(delivery.endpointId, endpoint.id);
  assert.equal(delivery.nextAttemptAt, null);
  assert(delivery.completedAt! >= delivery.createdAt);
  assert.deepEqual(attempts.map(({ outcome, statusCode }) => ({ outcome, statusCode })), [{ outcome: "DELIVERED", statusCode: 204 }]);
  assert.equal(received.length, 1);
  const event = await verifyWebhook({ secret, ...received[0]! });
  assert.deepEqual(event, { id: first.id, type: "order.created", timestamp: event.timestamp, test: false, data: message.payload });
  assert(Math.abs(Date.now() - event.timestamp.getTime()) < 60_000);
  assert.equal((await ferry.send("shop-1", { eventType: "invoice.paid", payload: [] })).deliveries, 0);
});

test("manages consumers", async () => {
  const name = 'Shop "1" \\ é 😀\n';

  const changed = await ferry.putConsumer("shop-1", name);
  for (let i = 0; i < 120; i += 20) {
    await Promise.all(Array.from({ length: 20 }, (_, j) => ferry.putConsumer(`more-${i + j}`, "More")));
  }

  assert.equal(changed.name, name);
  assert.deepEqual(await ferry.consumer("shop-1"), changed);
  const all = await collect(ferry.consumers());
  assert.equal(all.length, 121, "two pages");
  assert.deepEqual(all.at(-1), changed, "newest first");
  await ferry.deleteConsumer("shop-1");
  await refused(404, ferry.consumer("shop-1"));
  await refused(404, ferry.deleteConsumer("shop-1"));
});

test("manages endpoints", async () => {
  const { endpoint } = await ferry.createEndpoint("shop-1", { url, description: "first", eventTypes: ["order.*", "invoice.paid"] });
  const { id } = endpoint;
  assert.deepEqual(endpoint.eventTypes, ["order.*", "invoice.paid"]);
  assert.deepEqual(endpoint.health, { consecutiveFailures: 0, failingSince: null, circuitOpenUntil: null });
  assert.deepEqual(await ferry.endpoint("shop-1", id), endpoint);
  assert.deepEqual(await collect(ferry.endpoints("shop-1")), [endpoint]);

  assert.equal((await ferry.updateEndpoint("shop-1", id, { status: "PAUSED" })).status, "PAUSED");
  const changed = await ferry.updateEndpoint("shop-1", id, { status: "ACTIVE", description: "second", eventTypes: [] });
  assert.deepEqual(changed, { ...endpoint, description: "second", eventTypes: [], updatedAt: changed.updatedAt });
  assert.equal(changed.template, null);

  const template = { text: "Order {{ data.id }}", list: [1, null] };
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { template })).template, template);
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { description: "third" })).template, template);
  assert.equal((await ferry.updateEndpoint("shop-1", id, { template: null })).template, null);
  await refused(400, ferry.updateEndpoint("shop-1", id, { template: "{{ order.id }}" }));
  const conditions = [{ field: "data.country", operator: "EQUALS", values: ["PL", "DE"] }] as const;
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { conditions })).conditions, conditions);
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { conditions: [] })).conditions, []);
  await refused(400, ferry.updateEndpoint("shop-1", id, { conditions: [{ field: "country", operator: "EXISTS" }] }));
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { headers: { "X-Key": "k", "X-Shop": "1" } })).headerNames, ["X-Key", "X-Shop"]);
  assert.deepEqual((await ferry.updateEndpoint("shop-1", id, { headers: { "X-Shop": null } })).headerNames, ["X-Key"]);
  await refused(400, ferry.updateEndpoint("shop-1", id, { headers: { Host: "example.com" } }));
  const second = await ferry.createEndpoint("shop-1", { url, eventTypes: ["never"], template });
  assert.deepEqual(second.endpoint.template, template);
  await ferry.deleteEndpoint("shop-1", second.endpoint.id);

  const secret = await ferry.rotateSecret("shop-1", id, 0);
  assert.equal((await awaitDelivery(await ferry.sendTest("shop-1", id))).delivery.eventType, "signalferry.test");
  assert.equal((await verifyWebhook({ secret, ...received[0]! })).type, "signalferry.test");

  await ferry.deleteEndpoint("shop-1", id);
  assert.deepEqual(await collect(ferry.endpoints("shop-1")), []);
  // everything but the URL can be left out
  assert.deepEqual((await ferry.createEndpoint("shop-1", { url })).endpoint.eventTypes, []);
});

test("describes events", async () => {
  const example = { total: 49.9, text: '"é\n', list: [true, null, {}] };
  const paid = await ferry.putEventType("order.paid", { description: "Paid", example });
  const created = await ferry.putEventType("order.created");
  assert.deepEqual(paid, { name: "order.paid", description: "Paid", example });
  assert.deepEqual(created, { name: "order.created", description: "", example: null });
  assert.deepEqual(await collect(ferry.eventTypes()), [created, paid]);

  const { endpoint, secret } = await ferry.createEndpoint("shop-1", { url });
  assert.equal((await awaitDelivery(await ferry.sendTest("shop-1", endpoint.id, "order.paid"))).delivery.eventType, "order.paid");
  const event = await verifyWebhook({ secret, ...received[0]! });
  assert.deepEqual([event.type, event.test, event.data], ["order.paid", true, example]);
  await refused(400, ferry.sendTest("shop-1", endpoint.id, "order.created"));

  await ferry.deleteEventType("order.created");
  assert.deepEqual(await collect(ferry.eventTypes()), [paid]);
  await refused(404, ferry.deleteEventType("order.created"));
  await refused(400, ferry.putEventType("order.created", { description: "x".repeat(501) }));
});

test("lets a customer into the portal", async () => {
  const link = await ferry.createPortalLink("shop-1", { returnUrl: "https://acme.example", validMinutes: 7 * 24 * 60 });
  const days = (link.expiresAt.getTime() - Date.now()) / 86_400_000;
  assert(days > 6.9 && days < 7.1, `${days} days`);
  // the public address of the server is not the one of this test
  const path = link.url.slice(link.url.indexOf("/portal/open/"));
  const open = () => fetch(address + path, { redirect: "manual" });
  assert.equal(new URL((await open()).headers.get("Location")!, address).pathname, "/portal");

  await ferry.endPortalAccess("shop-1");

  assert.notEqual(new URL((await open()).headers.get("Location") ?? "/", address).pathname, "/portal");
  await refused(404, ferry.createPortalLink("unknown"));
  await refused(400, ferry.createPortalLink("shop-1", { returnUrl: "javascript:alert(1)" }));
  await refused(400, ferry.createPortalLink("shop-1", { validMinutes: 8 * 24 * 60 }));
});

test("sends deliveries again", async () => {
  const { endpoint } = await ferry.createEndpoint("shop-1", { url });
  const { id: messageId } = await ferry.send("shop-1", { eventType: "order.created", payload: {} });
  const { id } = await only(ferry.deliveries({ messageId }));
  await awaitDelivery(id);

  assert.equal((await ferry.retryDelivery(id)).id, id);

  assert.equal((await awaitDelivery(id)).attempts.length, 2);
  assert.equal((await only(ferry.deliveries({ endpointId: endpoint.id, status: "SUCCEEDED" }))).id, id);
  assert.deepEqual(await collect(ferry.deliveries({ endpointId: endpoint.id, status: "FAILED" })), []);
  assert.equal(await ferry.replayFailed("shop-1", endpoint.id, new Date(Date.now() - 60_000)), 0);
});

test("explains what is wrong", async () => {
  const message = { eventType: "order.created", payload: {}, key: "order-1" };
  await ferry.send("shop-1", message);

  await refused(401, new SignalFerryClient({ address, apiKey: "sf_wrong" }).send("shop-1", message));
  await refused(404, ferry.send("unknown", message));
  assert.match((await refused(409, ferry.send("shop-1", { ...message, payload: { n: 1 } }))).message, /already used with a different message/);
  assert("eventType" in (await refused(400, ferry.send("shop-1", { eventType: "not a type", payload: {} }))).errors);
  await refused(400, ferry.createEndpoint("shop-1", { url: "ftp://example.com" }));
  await refused(413, ferry.send("shop-1", { eventType: "a.b", payload: ["x".repeat(300_000)] }));
});

test("waits when the limit of messages is reached", async () => {
  await admin("PUT", `/${tenantId}/limits`, { messagesPerSecond: 2 });
  const start = performance.now();

  // 20 at once are allowed after a quiet moment
  const accepted = await Promise.all(Array.from({ length: 23 }, () => ferry.send("shop-1", { eventType: "a.b", payload: {} })));

  assert.equal(new Set(accepted.map(({ id }) => id)).size, 23);
  assert(performance.now() - start > 1000);
});
