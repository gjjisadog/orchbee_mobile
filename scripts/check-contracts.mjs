import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import * as p from "../packages/protocol/dist/index.js";

const read = (path) =>
  readFileSync(new URL("../" + path, import.meta.url), "utf8").trim();
for (const [name, schema] of Object.entries({
  snapshot: p.SnapshotV1,
  "pairing-qr": p.PairingQrV1,
  "ws-requests": p.RequestV1.array().nonempty(),
  "ws-pushes": p.PushV1.array().nonempty(),
  "webview-bridge": p.WebViewBridgeV1.array().nonempty(),
  "upstream-events": p.UpstreamEventsV1,
  "upstream-terminal": p.UpstreamTerminalV1,
})) {
  const file = "packages/protocol/fixtures/" + name + ".v1.json";
  if (name.startsWith("upstream-"))
    for (const line of read(file + "l").split("\n"))
      schema.parse(JSON.parse(line));
  else schema.parse(JSON.parse(read(file)));
}
for (const name of [
  "xterm.js",
  "xterm.css",
  "terminal.html",
  "terminal-bridge.js",
]) {
  const content = read("apps/android/app/src/main/assets/terminal/" + name);
  assert(content.length, name);
  assert.doesNotMatch(
    content,
    /(?:https?:)?\/\/(?:[^/\s"']*cdn|unpkg|ajax\.googleapis|esm\.sh)|(?:src\s*=|href\s*=|url\(|@import)\s*["']?(?:https?:)?\/\//i,
    name,
  );
  if (name.startsWith("xterm."))
    assert(
      content ===
        read(
          "node_modules/@xterm/xterm/" +
            (name.endsWith("js") ? "lib/" : "css/") +
            name,
        ),
      "Run node scripts/sync-xterm-assets.mjs",
    );
}
execFileSync(
  process.execPath,
  ["--test", join(import.meta.dirname, "terminal-bridge.test.mjs")],
  { stdio: "inherit" },
);
const dir = mkdtempSync(join(tmpdir(), "orchbee-plist-"));
try {
  const file = join(dir, "bridge.plist");
  execFileSync(process.execPath, [
    join(import.meta.dirname, "install-launchd.mjs"),
    "--dry-run",
    "--output",
    file,
    "--caffeinate",
    "--orchbee-bin",
    "/tmp/test & verify/orchbee",
    "--session",
    "test",
  ]);
  execFileSync("/usr/bin/plutil", ["-lint", file], { stdio: "inherit" });
  const job = JSON.parse(
    execFileSync("/usr/bin/plutil", ["-convert", "json", "-o", "-", file]),
  );
  assert.deepEqual(job.ProgramArguments.slice(0, 3), [
    "/usr/bin/caffeinate",
    "-i",
    process.execPath,
  ]);
  assert(
    job.KeepAlive &&
      job.RunAtLoad &&
      job.ThrottleInterval === 10 &&
      job.ProgramArguments.includes("/tmp/test & verify/orchbee"),
  );
} finally {
  rmSync(dir, { recursive: true, force: true });
}
console.log("Protocol fixtures, offline terminal and LaunchAgent OK");
