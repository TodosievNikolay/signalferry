// Checks what the proxy does with requests while the server stops and starts again, see "The proxy repeats by the same rule
// during an update" in docs/ARCHITECTURE.md. With the real server the critical moment lasts some milliseconds. So this
// script takes the place of the server and closes the connection of every first attempt.
//
//   node check.mjs http://localhost
//
// The Caddy at this address must use the Caddyfile of this project and find this computer under the name "signalferry".
import assert from "node:assert/strict";
import http from "node:http";
import { setTimeout as sleep } from "node:timers/promises";

const [proxy] = process.argv.slice(2);
const PORT = 8086;

/** What has arrived here: the bodies of all attempts of each request. */
const attempts = new Map();

const server = http.createServer((request, response) => {
    const { "x-name": name, "x-first": first } = request.headers;
    const earlier = attempts.get(name) ?? [];
    attempts.set(name, earlier);
    if (earlier.length === 0 && first === "unread") {
        earlier.push(undefined);
        request.socket.destroy();
        return;
    }
    const parts = [];
    request.on("data", part => parts.push(part)).on("end", () => {
        earlier.push(Buffer.concat(parts).toString());
        if (earlier.length === 1 && first === "no-answer") {
            request.socket.destroy();
        } else {
            response.end("done");
        }
    });
});
const listen = () => new Promise(resolve => server.listen(PORT, resolve));

let number = 0;
async function call(method, path, { first, key, body } = {}) {
    const name = String(++number);
    const response = await fetch(proxy + path, {
        method, body, duplex: "half",
        headers: { "x-name": name, ...(first && { "x-first": first }), ...(key && { "Idempotency-Key": key }) },
    });
    await response.text();
    return { status: response.status, attempts: attempts.get(name) ?? [] };
}

const small = JSON.stringify({ eventType: "order.created", payload: { id: 17 } });
// the largest request that the server accepts
const large = "x".repeat(256 * 1024);
const inPieces = () => new Blob([large]).stream();
const messages = "/v1/consumers/shop-42/messages";

await listen();
for (let i = 0; (await fetch(proxy).catch(() => ({}))).status !== 200; i++) {
    assert(i < 100, `nothing answers at ${proxy}`);
    await sleep(100);
}

for (const first of ["unread", "no-answer"]) {
    for (const [method, path, options] of [
        ["GET", "/login"],
        ["PUT", "/v1/consumers/shop-42", { body: small }],
        ["PATCH", "/v1/consumers/shop-42/endpoints/1", { body: small }],
        ["POST", messages, { key: "order-17", body: small }],
        ["POST", messages, { key: "order-18", body: large }],
        ["POST", messages, { key: "order-19", body: inPieces(), sent: large }],
        ["POST", "/in/0199", { body: small }],
        ["POST", "/in/0199/secret", { body: large }],
    ]) {
        const { status, attempts } = await call(method, path, { ...options, first });
        assert.equal(status, 200, `${method} ${path}, first attempt ${first}`);
        assert.equal(attempts.length, 2);
        assert.equal(attempts[1], options?.sent ?? options?.body ?? "", "the body has to arrive again as it was");
    }
    for (const [method, path, options] of [
        ["POST", messages, { body: small }],
        ["POST", "/v1/consumers/shop-42/endpoints", { key: "ignored-here", body: small }],
        ["POST", "/login", { body: "email=a" }],
        ["DELETE", "/v1/consumers/shop-42"],
    ]) {
        const { status, attempts } = await call(method, path, { ...options, first });
        assert.equal(status, 502, `${method} ${path}, first attempt ${first}`);
        assert.equal(attempts.length, 1, `${method} ${path} could happen twice`);
    }
}
console.log("Without an answer, only what has the same result twice is sent again.");

server.closeAllConnections();
await new Promise(resolve => server.close(resolve));
const waiting = [call("GET", "/login"), call("POST", messages, { body: small }), call("DELETE", "/v1/consumers/shop-42")];
await sleep(2000);
assert.deepEqual(await Promise.race([...waiting, "still waiting"]), "still waiting");
await listen();
for (const { status, attempts } of await Promise.all(waiting)) {
    assert.deepEqual([status, attempts.length], [200, 1]);
}
console.log("While there is no server, everything waits for it.");
process.exit(0);
