// The other tests use the sources. This one installs the finished package like an application does.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";

const PACKAGE = join(import.meta.dirname, "..");
const TSC = join(PACKAGE, "node_modules", "typescript", "bin", "tsc");
let application: string;

function run(...command: string[]): string {
  return execFileSync(process.execPath, command, { cwd: application, encoding: "utf8" });
}

before(() => {
  const npm = process.env.npm_execpath;
  assert(npm, "start the tests with npm test");
  application = mkdtempSync(join(tmpdir(), "signalferry-"));
  execFileSync(process.execPath, [npm, "pack", "--pack-destination", application], { cwd: PACKAGE, stdio: "pipe" });
  const archive = readdirSync(application).find((name) => name.endsWith(".tgz"))!;
  writeFileSync(join(application, "package.json"), '{"private": true}');
  run(npm, "install", "--offline", "--no-audit", "--no-fund", `./${archive}`);
});

after(() => rmSync(application, { recursive: true, force: true }));

test("contains only the library", () => {
  const files = readdirSync(join(application, "node_modules", "signalferry"), { recursive: true, encoding: "utf8" });
  assert.deepEqual(files.filter((name) => !/^dist([\\/]\w+(\.d\.ts|\.js))?$/.test(name)).sort(), ["README.md", "package.json"]);
  assert.deepEqual(readdirSync(join(application, "node_modules")).filter((name) => !name.startsWith(".")), ["signalferry"]);
});

test("can be loaded with import and with require", () => {
  const use = `new SignalFerryClient({ address: "https://example.com", apiKey: "sf_test" }).consumers();
    console.log(typeof verifyWebhook);`;
  writeFileSync(join(application, "a.mjs"),
    `import { SignalFerryClient } from "signalferry"; import { verifyWebhook } from "signalferry/webhook"; ${use}`);
  writeFileSync(join(application, "b.cjs"),
    `const { SignalFerryClient } = require("signalferry"); const { verifyWebhook } = require("signalferry/webhook"); ${use}`);

  assert.equal(run("a.mjs").trim(), "function");
  assert.equal(run("b.cjs").trim(), "function");
});

test("its types fit into an application, with the types of a browser or of Node", () => {
  writeFileSync(join(application, "app.mts"), `
    import { type Accepted, RefusedError, SignalFerryClient } from "signalferry";
    import { verifyWebhook } from "signalferry/webhook";
    interface Order { id: number }
    export async function send(ferry: SignalFerryClient, order: Order): Promise<Accepted | number> {
      try {
        for await (const { status } of ferry.deliveries({ status: "FAILED" })) {
          // @ts-expect-error there is no such status
          if (status === "LOST") break;
        }
        // @ts-expect-error finished JSON text is a mistake
        await ferry.send("shop-1", { eventType: "a.b", payload: "{}" });
        return await ferry.send("shop-1", { eventType: "a.b", payload: order });
      } catch (e) {
        if (e instanceof RefusedError) return e.status;
        throw e;
      }
    }
    export const type = async (request: Request, secret: string) =>
      (await verifyWebhook({ secret, headers: request.headers, body: await request.text() })).type;`);
  const strict = ["--noEmit", "--strict", "--exactOptionalPropertyTypes", "--skipLibCheck", "false", "--module", "nodenext", "app.mts"];

  run(TSC, ...strict, "--lib", "es2023,dom", "--types", "");
  run(TSC, ...strict, "--lib", "es2023", "--types", "node", "--typeRoots", join(PACKAGE, "node_modules", "@types"));
});
