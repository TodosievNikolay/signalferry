// Sends messages to a SignalFerry server and fails unless every one of them arrives as a webhook.
//
//   URL=https://localhost:8443 KEY=sf_… RECEIVER=10.0.2.2 node load.mjs <name> <port> <messages/s> <bytes> <seconds>
//
// Without seconds it sends until it gets SIGTERM. RECEIVER is the address of this computer, seen from the server. It also
// fails if an answer takes longer than PATIENCE, in seconds.
import http from "node:http";
import { setTimeout as sleep } from "node:timers/promises";

const [name, port, rate, bytes, seconds] = process.argv.slice(2).map((value, i) => i === 0 ? value : Number(value));
const { URL: url, KEY: key, RECEIVER: receiver, PATIENCE: patience = "60" } = process.env;

const arrived = new Map();
const accepted = new Map();
const refused = [];
let longest = 0;
let sending = true;
process.on("SIGTERM", () => sending = false);

const server = http.createServer((request, response) => {
    request.resume().on("end", () => {
        const id = request.headers["webhook-id"];
        arrived.set(id, arrived.get(id) ?? performance.now());
        response.writeHead(204).end();
    });
}).listen(port);

async function call(method, path, body, headers = {}) {
    const response = await fetch(url + path, {
        method,
        headers: { Authorization: `Bearer ${key}`, "Content-Type": "application/json", ...headers },
        body: JSON.stringify(body),
    });
    if (!response.ok) {
        throw new Error(`${method} ${path}: ${response.status} ${await response.text()}`);
    }
    return response.json();
}

async function send(number) {
    const start = performance.now();
    try {
        const message = await call("POST", `/v1/consumers/${name}/messages`,
            { eventType: "order.created", payload: { number, text: "x".repeat(bytes) } }, { "Idempotency-Key": `${name}-${number}` });
        accepted.set(message.id, start);
    } catch (error) {
        refused.push(`${error} ${error.cause ?? ""}`);
    }
    longest = Math.max(longest, performance.now() - start);
}

await call("PUT", `/v1/consumers/${name}`, { name });
await call("POST", `/v1/consumers/${name}/endpoints`, { url: `http://${receiver}:${port}/` });

const calls = [];
const start = performance.now();
for (let number = 0; sending && (!seconds || number < rate * seconds); number++) {
    await sleep(Math.max(0, start + number * 1000 / rate - performance.now()));
    calls.push(send(number));
}
await Promise.all(calls);
const sent = performance.now();
const missing = () => [...accepted.keys()].filter(id => !arrived.has(id)).length;
while (missing() > 0 && performance.now() - sent < 120_000) {
    await sleep(100);
}
const times = [...accepted].filter(([id]) => arrived.has(id)).map(([id, from]) => arrived.get(id) - from).sort((a, b) => a - b);
const percentile = p => Math.round(times[Math.min(times.length - 1, Math.floor(times.length * p / 100))]);
console.log(`${name}: ${accepted.size} of ${calls.length} messages accepted, ${missing()} did not arrive; from call to webhook: `
    + `p50 ${percentile(50)} ms, p99 ${percentile(99)} ms, max ${percentile(100)} ms; longest answer ${Math.round(longest)} ms`);
refused.slice(0, 3).forEach(error => console.log(`refused: ${error}`));
server.close();
if (longest > patience * 1000) {
    console.log(`Nobody should have to wait longer than ${patience} s.`);
}
process.exit(refused.length > 0 || missing() > 0 || accepted.size === 0 || longest > patience * 1000 ? 1 : 0);
