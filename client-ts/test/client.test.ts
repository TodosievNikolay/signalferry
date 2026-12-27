// What the client does when things go wrong. live.ts shows that it speaks the same language as the real server.
import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { inspect } from "node:util";
import { type ClientOptions, type Message, RefusedError, SignalFerryClient, SignalFerryError, UnavailableError } from "../src/index.ts";
import { FakeServer } from "./fake-server.ts";

const ID = "0198c5a0-0000-7000-8000-000000000001";
const ACCEPTED = { id: ID, deliveries: 2 };
const MESSAGE: Message = { eventType: "order.created", payload: { total: 49.9 }, key: "order-1" };
const TIME = "2026-12-23T10:00:00.123456Z";
const ENDPOINT = { url: "https://example.com" };

function created(status = "ACTIVE") {
  return {
    endpoint: {
      id: ID, url: "https://example.com", description: "", eventTypes: [], status, statusReason: null,
      health: { consecutiveFailures: 0, failingSince: null, circuitOpenUntil: null }, createdAt: TIME, updatedAt: TIME,
    },
    secret: "top-secret",
  };
}

let server: FakeServer;
let client: SignalFerryClient;

function connect(options: Partial<ClientOptions> = {}) {
  return new SignalFerryClient({ address: server.address, apiKey: "sf_test", ...options });
}

beforeEach(async () => {
  server = await FakeServer.start();
  client = connect();
});

afterEach(() => server.stop());

async function addressWhereNobodyListens(): Promise<string> {
  const other = await FakeServer.start();
  const { address } = other;
  await other.stop();
  return address;
}

async function collect<T>(items: AsyncIterable<T>, limit = Infinity): Promise<T[]> {
  const result: T[] = [];
  for await (const item of items) {
    result.push(item);
    if (result.length === limit) {
      break;
    }
  }
  return result;
}

async function failure<T extends SignalFerryError>(type: new (...args: never[]) => T, call: Promise<unknown>): Promise<T> {
  const error = await call.then(() => assert.fail("the call should have failed"), (e: unknown) => e);
  assert(error instanceof type, inspect(error));
  assert(error instanceof SignalFerryError);
  assert.equal(error.name, type.name);
  return error;
}

test("sends a message", async () => {
  server.answer(202, ACCEPTED, { "Idempotent-Replayed": "true" });

  assert.deepEqual(await client.send("shop-1", MESSAGE), { id: ID, deliveries: 2, replayed: true });

  const [request] = server.requests;
  assert.equal(request!.call, "POST /v1/consumers/shop-1/messages");
  assert.equal(request!.headers.authorization, "Bearer sf_test");
  assert.equal(request!.headers["idempotency-key"], "order-1");
  assert.equal(request!.headers["content-type"], "application/json");
  assert.equal(request!.body, '{"eventType":"order.created","payload":{"total":49.9}}');
});

test("repeats a message unchanged and with the same key until there is an answer", async () => {
  server.answer(500).answer(503, "<html>busy</html>").loseTheAnswer().answer(202, ACCEPTED);
  const payload = { total: 1 };

  // no key of its own: the random one must stay the same too
  const sending = client.send("shop-1", { eventType: "order.created", payload });
  payload.total = 2;

  assert.equal((await sending).id, ID);
  assert.equal(server.requests.length, 4);
  assert.equal(new Set(server.requests.map((request) => request.headers["idempotency-key"])).size, 1);
  assert.match(String(server.requests[0]!.headers["idempotency-key"]), /^[0-9a-f-]{36}$/);
  assert.equal(new Set(server.requests.map((request) => request.body)).size, 1);
  assert.match(server.requests[3]!.body, /"total":1/);
});

test("does not wait forever for the rest of an answer", async () => {
  client = connect({ timeoutMs: 300 });
  server.stopInTheMiddle().answer(202, ACCEPTED);

  assert.equal((await client.send("shop-1", MESSAGE)).id, ID);
  assert.equal(server.requests.length, 2);
});

test("says when there was no answer in time", async () => {
  client = connect({ timeoutMs: 200, retryForMs: 0 });
  server.stopInTheMiddle();

  const error = await failure(UnavailableError, client.send("shop-1", MESSAGE));
  assert.match(error.message, /: no answer within 200 ms; gave up after 1 attempt in /);
});

test("waits as long as the server asks for", async () => {
  server.answer(429, { detail: "slow down" }, { "Retry-After": "1" }).answer(202, ACCEPTED);

  await client.send("shop-1", MESSAGE);

  const pause = server.requests[1]!.atMs - server.requests[0]!.atMs;
  assert(pause >= 1000 && pause < 3000, `${pause} ms`);
});

test("does not wait if it would give up anyway", async () => {
  server.answer(429, { detail: "slow down" }, { "Retry-After": "3600" });

  const error = await failure(UnavailableError, client.send("shop-1", MESSAGE));
  assert.match(error.message, /^POST \/v1\/consumers\/shop-1\/messages: 429 slow down; gave up after 1 attempt in /);
});

test("gives up after a while", async () => {
  client = connect({ retryForMs: 700 });
  for (let i = 0; i < 20; i++) {
    server.loseTheAnswer();
  }

  const error = await failure(UnavailableError, client.send("shop-1", MESSAGE));
  assert.match(error.message, /the connection broke \(.+\); gave up after \d attempts/);
  assert(error.cause instanceof Error);
  assert(server.requests.length >= 3 && server.requests.length <= 6, `${server.requests.length} requests`);
});

test("can be told not to repeat", async () => {
  client = connect({ retryForMs: 0 });
  server.answer(500);

  await failure(UnavailableError, client.send("shop-1", MESSAGE));
  assert.equal(server.requests.length, 1);
});

test("does not repeat what the server refuses", async () => {
  server.answer(400, { detail: "validation failed", errors: { url: "must not be blank" } })
    .answer(301, "", { Location: `${server.address}/elsewhere` });

  const error = await failure(RefusedError, client.createEndpoint("shop-1", { url: "" }));
  assert.equal(error.status, 400);
  assert.deepEqual(error.errors, { url: "must not be blank" });
  assert.equal(error.message, 'POST /v1/consumers/shop-1/endpoints: 400 validation failed {"url":"must not be blank"}');
  assert.match((await failure(RefusedError, client.consumer("shop-1"))).message, /: 301$/);
  assert.equal(server.requests.length, 2);
});

test("an event can be described twice", async () => {
  server.loseTheAnswer().answer(200, { name: "order.paid", description: "", example: { total: 1 } });

  const type = await client.putEventType("order.paid", { example: { total: 1 } });

  assert.deepEqual(type, { name: "order.paid", description: "", example: { total: 1 } });
  assert.deepEqual(server.requests.map(({ call, body }) => [call, body]),
    Array(2).fill(["PUT /v1/event-types/order.paid", '{"example":{"total":1}}']));
  for (const name of ["", ".", "..", "order.*", "../consumers", "a/b", "order.", "order.paid\n"]) {
    await assert.rejects(client.putEventType(name), TypeError, name);
    await assert.rejects(client.deleteEventType(name), TypeError, name);
  }
  assert.equal(server.requests.length, 2);
});

test("does not create two endpoints when an answer is lost", async () => {
  server.loseTheAnswer();

  const error = await failure(UnavailableError, client.createEndpoint("shop-1", ENDPOINT));
  assert.match(error.message, /may have been carried out/);
  assert.equal(server.requests.length, 1);
});

test("repeats anything that has surely not been done", async () => {
  const dead = await addressWhereNobodyListens();
  // "localhost" can have two IP addresses, and Node reports that in a different way
  client = connect({ address: [dead, dead.replace("127.0.0.1", "localhost"), "http://nobody.invalid", server.address] });
  server.answer(429).answer(201, created());

  assert.equal((await client.createEndpoint("shop-1", ENDPOINT)).secret, "top-secret");
  assert.equal(server.requests.length, 2);
});

test("an unknown kind of failure counts as if the request had been carried out", async () => {
  let calls = 0;
  client = connect({
    fetch: async () => {
      calls++;
      throw new TypeError("something new");
    },
  });

  const error = await failure(UnavailableError, client.createEndpoint("shop-1", ENDPOINT));
  assert.match(error.message, /the connection broke \(something new\); it is not repeated/);
  assert.equal(calls, 1);
});

test("knows which failures mean that there was no connection", async () => {
  const refused = Object.assign(new Error("refused"), { code: "ECONNREFUSED", syscall: "connect" });
  const tooSlow = Object.assign(new Error("too slow"), { code: "ETIMEDOUT", syscall: "connect" });
  // the same code, but from a connection that existed
  const silent = Object.assign(new Error("silent"), { code: "ETIMEDOUT", syscall: "read" });

  for (const [cause, notDone] of [[refused, true], [tooSlow, true], [new AggregateError([tooSlow, refused]), true],
    [silent, false], [new AggregateError([refused, silent]), false], [new AggregateError([]), false]] as const) {
    client = connect({
      retryForMs: 0,
      fetch: async () => {
        throw new TypeError("fetch failed", { cause });
      },
    });
    const { message } = await failure(UnavailableError, client.createEndpoint("shop-1", ENDPOINT));
    assert.match(message, notDone ? /: no connection; gave up/ : /may have been carried out/);
  }
});

test("a link into the portal can be created twice", async () => {
  server.loseTheAnswer().answer(201, { url: "https://example.com/portal/open/top-secret", expiresAt: TIME });

  const link = await client.createPortalLink("shop-1", { returnUrl: "https://acme.example/settings" });

  assert.deepEqual(link, { url: "https://example.com/portal/open/top-secret", expiresAt: new Date(TIME) });
  assert.equal(server.requests.length, 2);
  for (const request of server.requests) {
    assert.equal(request.call, "POST /v1/consumers/shop-1/portal-links");
    assert.equal(request.body, '{"validMinutes":10,"returnUrl":"https://acme.example/settings"}');
  }
});

test("a repeated delete may find nothing", async () => {
  const gone = { detail: "endpoint not found" };
  server.loseTheAnswer().answer(404, gone).answer(404, gone);

  await client.deleteEndpoint("shop-1", ID);
  assert.match((await failure(RefusedError, client.deleteEndpoint("shop-1", ID))).message, /: 404 endpoint not found$/);
});

test("goes to the next node and stays there", async () => {
  const second = await FakeServer.start();
  try {
    client = connect({ address: [server.address, `${second.address}/`] });
    server.loseTheAnswer();
    second.answer(202, ACCEPTED).answer(202, ACCEPTED);

    await client.send("shop-1", MESSAGE);
    await client.send("shop-1", MESSAGE);

    assert.equal(server.requests.length, 1);
    assert.deepEqual(second.requests.map((request) => request.call), Array(2).fill("POST /v1/consumers/shop-1/messages"));
    assert(second.requests[0]!.atMs - server.requests[0]!.atMs < 1000, "the next node is asked at once");
  } finally {
    await second.stop();
  }
});

test("a call that fails late does not send the others back", async () => {
  const [second, third] = [await FakeServer.start(), await FakeServer.start()];
  try {
    client = connect({ address: [server.address, second.address, third.address], timeoutMs: 500 });
    server.stopInTheMiddle().loseTheAnswer();
    second.loseTheAnswer();
    third.answer(202, ACCEPTED).answer(202, ACCEPTED);

    const slow = client.send("shop-1", MESSAGE);
    while (server.requests.length === 0) {
      await new Promise((resolve) => setTimeout(resolve, 5));
    }
    await client.send("shop-1", MESSAGE);
    await slow;

    assert.equal(second.requests.length, 1);
    assert.equal(third.requests.length, 2);
  } finally {
    await Promise.all([second.stop(), third.stop()]);
  }
});

test("many calls at the same time leave a dead node together", async () => {
  const dead = await addressWhereNobodyListens();
  client = connect({ address: [dead, server.address] });
  for (let i = 0; i < 25; i++) {
    server.answer(202, ACCEPTED);
  }

  await Promise.all(Array.from({ length: 24 }, () => client.send("shop-1", MESSAGE)));
  await client.send("shop-1", MESSAGE);

  assert.equal(server.requests.length, 25);
});

test("sends the ordering key only if there is one", async () => {
  server.answer(202, ACCEPTED).answer(202, ACCEPTED);

  await client.send("shop", MESSAGE);
  await client.send("shop", { ...MESSAGE, orderingKey: "order 17" });

  assert.deepEqual(server.requests.map((request) => JSON.parse(request.body)), [
    { eventType: "order.created", payload: { total: 49.9 } },
    { eventType: "order.created", payload: { total: 49.9 }, orderingKey: "order 17" },
  ]);
  await assert.rejects(client.send("shop", { ...MESSAGE, orderingKey: "" }), TypeError);
  await assert.rejects(client.send("shop", { ...MESSAGE, orderingKey: "x".repeat(201) }), TypeError);
});

test("loads the next page only when it is needed", async () => {
  const consumer = (i: number) => ({ key: `shop-${i}`, name: "Shop", createdAt: TIME });
  const page = { data: [consumer(0), consumer(1)], nextCursor: ID };
  server.answer(200, page).answer(200, page).answer(200, { data: [consumer(2)], nextCursor: null });

  assert.deepEqual((await collect(client.consumers(), 2)).map(({ key }) => key), ["shop-0", "shop-1"]);
  assert.equal(server.requests.length, 1);

  assert.deepEqual((await collect(client.consumers())).map(({ key }) => key), ["shop-0", "shop-1", "shop-2"]);
  assert.deepEqual(server.requests.map((request) => request.call),
    ["GET /v1/consumers?limit=100", "GET /v1/consumers?limit=100", `GET /v1/consumers?limit=100&cursor=${ID}`]);
});

test("combines the conditions of a list", async () => {
  server.answer(200, { data: [], nextCursor: null });

  assert.deepEqual(await collect(client.deliveries({ endpointId: ID, status: "FAILED" })), []);
  assert.equal(server.requests[0]!.call, `GET /v1/deliveries?limit=100&endpointId=${ID}&status=FAILED`);
});

test("changes only what is mentioned", async () => {
  server.answer(200, created().endpoint);

  await client.updateEndpoint("shop-1", ID, { eventTypes: [], status: "ACTIVE" });
  assert.equal(server.requests[0]!.body, '{"eventTypes":[],"status":"ACTIVE"}');
});

test("an endpoint can have headers of its own", async () => {
  server.answer(201, created()).answer(200, { ...created().endpoint, headerNames: ["X-Key"] });

  const { endpoint } = await client.createEndpoint("shop-1", { ...ENDPOINT, headers: { Authorization: "Bearer a" } });
  const changed = await client.updateEndpoint("shop-1", ID, { headers: { "X-Key": "b", Authorization: null } });

  // an older server does not know them
  assert.deepEqual(endpoint.headerNames, []);
  assert.deepEqual(changed.headerNames, ["X-Key"]);
  assert.deepEqual(server.requests.map(({ body }) => body), [
    '{"url":"https://example.com","headers":{"Authorization":"Bearer a"}}', '{"headers":{"X-Key":"b","Authorization":null}}']);
});

test("an endpoint can choose events by their content", async () => {
  const conditions = [{ field: "data.total", operator: "BETWEEN", values: ["1", "2"] }];
  server.answer(201, created()).answer(200, { ...created().endpoint, conditions });

  const { endpoint } = await client.createEndpoint("shop-1", { ...ENDPOINT, conditions: [
    { field: "data.country", operator: "EQUALS", values: ["PL", "DE"] }, { field: "data.vat", operator: "MISSING" }] });
  const changed = await client.updateEndpoint("shop-1", ID, { conditions: [] });

  // an older server does not know them, and a newer one knows more
  assert.deepEqual(endpoint.conditions, []);
  assert.deepEqual(changed.conditions, [{ field: "data.total", operator: "UNKNOWN", values: ["1", "2"] }]);
  assert.deepEqual(server.requests.map(({ body }) => body), [
    '{"url":"https://example.com","conditions":[{"field":"data.country","operator":"EQUALS","values":["PL","DE"]},{"field":"data.vat","operator":"MISSING"}]}',
    '{"conditions":[]}']);
});

test("says when something else answers", async () => {
  for (const answer of ["<html>Welcome</html>", "null", "[]", '{"key":"shop-1"}', '{"key":1,"name":"","createdAt":""}',
    '{"key":"shop-1","name":"Shop","createdAt":"yesterday"}']) {
    server.answer(200, answer);
    const error = await failure(UnavailableError, client.consumer("shop-1"));
    assert.match(error.message, /does not answer like SignalFerry; is the address right\?$/, answer);
  }
});

test("understands a server that knows more", async () => {
  server.answer(201, { ...created("ARCHIVED"), more: true });

  assert.equal((await client.createEndpoint("shop-1", ENDPOINT)).endpoint.status, "UNKNOWN");
});

test("secrets stay out of logs, but can be passed on", async () => {
  server.answer(201, created()).answer(201, { url: "https://example.com/top-secret", expiresAt: TIME });

  const endpoint = await client.createEndpoint("shop-1", ENDPOINT);
  const link = await client.createPortalLink("shop-1");

  for (const value of [endpoint, link]) {
    assert.doesNotMatch(inspect({ value }, { depth: 9, showHidden: true }), /top-secret/);
    assert.match(inspect(value), /\*\*\*/);
    assert.match(JSON.stringify(value), /top-secret/);
  }
  assert.doesNotMatch(inspect(client, { depth: 9, showHidden: true }), /sf_test/);
});

test("the API key can have a line break at the end, but nothing else that is not a key", async () => {
  server.answer(202, ACCEPTED);
  await connect({ apiKey: "sf_from_a_file\n" }).send("shop-1", MESSAGE);
  assert.equal(server.requests[0]!.headers.authorization, "Bearer sf_from_a_file");

  for (const apiKey of ["", " ", "sf_a\nsf_b", "ключ", undefined as unknown as string]) {
    assert.throws(() => connect({ apiKey }), { name: "TypeError", message: "this is not an API key" });
  }
});

test("a consumer key or an id cannot lead to another URL", async () => {
  for (const key of ["", "..", "a/b", "../../admin", "a?b", "a b", "%2e%2e", "заказ", "shop-1\n"]) {
    await assert.rejects(client.send(key, MESSAGE), TypeError, key);
    assert.throws(() => client.endpoints(key), TypeError, key);
  }
  for (const id of ["", "..", `${ID}/retry`, `${ID}\n`, `../${ID}`]) {
    await assert.rejects(client.delivery(id), TypeError, id);
    await assert.rejects(client.deleteEndpoint("shop-1", id), TypeError, id);
  }
  assert.throws(() => client.deliveries({ messageId: "1&status=FAILED" }), TypeError);
  assert.equal(server.requests.length, 0);
});

test("refuses keys of messages that would not arrive unchanged", async () => {
  for (const key of ["", "заказ-1", "order 1", "order-1\n", "x".repeat(201)]) {
    await assert.rejects(client.send("shop-1", { ...MESSAGE, key }), TypeError, key);
  }
  assert.equal(server.requests.length, 0);
});

test("refuses a payload that is already JSON text", async () => {
  for (const payload of [JSON.stringify({ total: 1 }), null, undefined, 1]) {
    await assert.rejects(client.send("shop-1", { eventType: "a.b", payload: payload as unknown as object }),
      /the payload must be an object or an array/);
  }
  assert.equal(server.requests.length, 0);
});

test("refuses addresses and times that cannot work", () => {
  for (const address of ["hooks.example.com", "ftp://example.com", "https://example.com?x=1", "https:///path",
    "https://example.com#a", "", []]) {
    assert.throws(() => connect({ address }), TypeError, String(address));
  }
  assert.throws(() => connect({ address: "https://user:top-secret@example.com" }),
    (error: Error) => error instanceof TypeError && !error.message.includes("top-secret"));
  for (const options of [{ timeoutMs: 0 }, { timeoutMs: 1.5 }, { timeoutMs: 2 ** 31 }, { retryForMs: -1 }, { retryForMs: NaN }]) {
    assert.throws(() => connect(options), RangeError);
  }
});
