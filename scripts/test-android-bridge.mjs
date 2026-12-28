import { Runner, serve } from "../packages/bridge/dist/index.js";
import { spawn } from "node:child_process";
import { readFileSync } from "node:fs";
import { X509Certificate } from "node:crypto";
import assert from "node:assert/strict";

assert(process.argv[2], "Temporary Bridge directory required");
const opened = readFileSync(
  new URL(
    "../packages/protocol/fixtures/upstream-events.v1.jsonl",
    import.meta.url,
  ),
  "utf8",
).split("\n")[0];
const runner = new Runner(process.execPath, "test", (bin, _, options) =>
  spawn(
    bin,
    ["-e", "console.log(process.argv[1]);setTimeout(()=>{},15000)", opened],
    options,
  ),
);
const bridge = await serve(runner, { port: 0, dataDir: process.argv[2] });
process.stdin.resume();
process.stdin.once("end", () => void bridge.stop());
assert.equal(
  new X509Certificate(bridge.cert).publicKey.asymmetricKeyDetails.namedCurve,
  "prime256v1",
);
console.log(JSON.stringify(bridge.store.issue(bridge.cert)));
