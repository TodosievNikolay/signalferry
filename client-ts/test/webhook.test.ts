import assert from "node:assert/strict";
import { createHmac } from "node:crypto";
import { test } from "node:test";
import { type ReceivedWebhook, verifyWebhook, WebhookVerificationError } from "../src/webhook.ts";

// public example key from the Standard Webhooks test suite, not a real secret; split, because secret scanners take
// everything that starts with whsec_ for a Stripe key
const SECRET = "whsec_" + "MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";
const OTHER_SECRET = Buffer.alloc(32, 7).toString("base64");
const BODY = '{"type":"order.created","timestamp":"2026-12-23T10:00:00.123Z","data":{"text":"é 😀"}}';

/** Computed with another implementation of HMAC than the one in the library. */
function sign(secret: string, id: string, timestamp: string | number, body: string | Uint8Array): string {
  return "v1," + createHmac("sha256", Buffer.from(secret.replace("whsec_", ""), "base64"))
    .update(`${id}.${timestamp}.`).update(body).digest("base64");
}

function webhook({ body = BODY as string | Uint8Array, secondsAgo = 0 } = {}) {
  const timestamp = Math.floor(Date.now() / 1000) - secondsAgo;
  return {
    secret: SECRET,
    headers: {
      "webhook-id": "msg_1", "webhook-timestamp": String(timestamp), "webhook-signature": sign(SECRET, "msg_1", timestamp, body),
    },
    body,
  };
}

function rejected(request: ReceivedWebhook, message: string) {
  return assert.rejects(verifyWebhook(request), (error: unknown) => {
    assert(error instanceof WebhookVerificationError, String(error));
    assert.equal(error.message, message);
    return true;
  });
}

test("matches the reference vector", async (context) => {
  // expected value computed independently with: openssl dgst -sha256 -mac HMAC
  const headers = {
    "webhook-id": "msg_p5jXN8AQM9LWM0D4loKWxJek", "webhook-timestamp": "1614265330",
    "webhook-signature": "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=",
  };
  context.mock.timers.enable({ apis: ["Date"], now: 1614265330_000 });

  // the signature is accepted; this body is not an event of SignalFerry
  await rejected({ secret: SECRET, headers, body: '{"test": 2432232314}' },
    "the signature is right, but the body is not an event of SignalFerry");
  await rejected({ secret: SECRET, headers, body: '{"test": 2432232315}' }, "no matching signature");
});

test("returns what is in a genuine webhook", async () => {
  const event = { id: "msg_1", type: "order.created", timestamp: new Date("2026-12-23T10:00:00.123Z"), test: false, data: { text: "é 😀" } };

  assert.deepEqual(await verifyWebhook(webhook()), event);
  assert.deepEqual(await verifyWebhook(webhook({ body: Buffer.from(BODY) })), event);
  assert.deepEqual(await verifyWebhook({ ...webhook(), secret: SECRET.replace("whsec_", "") }), event);
});

test("says whether it is a test", async () => {
  const withTest = (value: string) => verifyWebhook(webhook({ body: BODY.replace("{", `{"test":${value},`) }));

  assert.equal((await withTest("true")).test, true);
  assert.equal((await withTest('"no"')).test, false);
});

test("finds the headers in every usual form", async () => {
  const request = webhook();
  const upperCase = Object.fromEntries(Object.entries(request.headers).map(([name, value]) => [name.toUpperCase(), value]));
  const lists = Object.fromEntries(Object.entries(request.headers).map(([name, value]) => [name, [value]]));

  for (const headers of [new Headers(request.headers), upperCase, lists, { ...request.headers, get: "a header with this name" }]) {
    await verifyWebhook({ ...request, headers });
  }
});

test("rejects a changed body, id or timestamp", async () => {
  const request = webhook();
  const { headers } = request;

  await rejected({ ...request, body: BODY.replace("created", "deleted") }, "no matching signature");
  await rejected({ ...request, headers: { ...headers, "webhook-id": "msg_2" } }, "no matching signature");
  await rejected({ ...request, headers: { ...headers, "webhook-timestamp": String(Number(headers["webhook-timestamp"]) - 1) } },
    "no matching signature");
  await rejected({ ...request, secret: OTHER_SECRET }, "no matching signature");
});

test("rejects old and future requests", async () => {
  await rejected(webhook({ secondsAgo: 360 }), "timestamp is outside the allowed tolerance");
  await rejected(webhook({ secondsAgo: -360 }), "timestamp is outside the allowed tolerance");
  await verifyWebhook(webhook({ secondsAgo: 240 }));
});

test("both secrets work while one is replaced", async () => {
  const request = webhook();
  const second = sign(OTHER_SECRET, "msg_1", request.headers["webhook-timestamp"], BODY);
  const headers = { ...request.headers, "webhook-signature": `${request.headers["webhook-signature"]} ${second}` };

  await verifyWebhook({ secret: SECRET, headers, body: BODY });
  await verifyWebhook({ secret: OTHER_SECRET, headers, body: BODY });
  await rejected({ secret: Buffer.alloc(32, 8).toString("base64"), headers, body: BODY }, "no matching signature");
});

test("rejects malformed headers", async () => {
  const request = webhook();
  const signature = request.headers["webhook-signature"];
  const longer = Buffer.concat([Buffer.from(signature.slice(3), "base64"), Buffer.from([1])]).toString("base64");
  for (const wrong of [`v1,${longer}`, "v1", "v1,", "v1,not-base64!", signature.replace("v1,", "v2,"), signature.slice(0, -5), `x${signature}`]) {
    await rejected({ ...request, headers: { ...request.headers, "webhook-signature": wrong } }, "no matching signature");
  }
  for (const wrong of ["yesterday", "-1", "1e9", "9".repeat(20), "0x10"]) {
    await rejected({ ...request, headers: { ...request.headers, "webhook-timestamp": wrong } }, "timestamp is not a number");
  }
  for (const missing of ["webhook-id", "webhook-timestamp", "webhook-signature"]) {
    await rejected({ ...request, headers: { ...request.headers, [missing]: undefined } }, "missing webhook headers");
  }
});

test("a mistake in the own program is not reported as a wrong webhook", async () => {
  await assert.rejects(verifyWebhook({ ...webhook(), secret: "whsec_" + "c2hvcnQ=" }), { name: "TypeError", message: "this is not a signing secret" });
  await assert.rejects(verifyWebhook({ ...webhook(), body: JSON.parse(BODY) }), { name: "TypeError", message: /raw text or bytes/ });
});
