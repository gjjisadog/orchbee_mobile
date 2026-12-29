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
  "workspace-explorer": {
    parse(value) {
      p.FileListResponseV1.parse(value.files);
      p.FileContentResponseV1.parse(value.file);
      p.SearchResponseV1.parse(value.search);
      p.GitStatusResponseV1.parse(value.gitStatus);
      p.GitDiffResponseV1.parse(value.gitDiff);
    },
  },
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
const pairing = JSON.parse(
  read("packages/protocol/fixtures/pairing-uri.v2.json"),
);
for (const sample of [pairing.ca, pairing.spki]) {
  assert.deepEqual(p.parsePairingInput(sample.uri), sample.expected);
  assert.equal(p.encodePairingUri(sample.expected), sample.uri);
}
assert.deepEqual(
  p.parsePairingInput(pairing.legacy.json),
  pairing.legacy.expected,
);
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
  const unit = join(dir, "orchbee-mobile-bridge.service");
  const install = join(import.meta.dirname, "install-systemd.mjs");
  const args = [
    install,
    "--dry-run",
    "--output",
    unit,
    "--mode",
    "tailscale-serve",
    "--orchbee-bin",
    "/tmp/test %u $HOME/orchbee",
    "--session",
    "test",
  ];
  execFileSync(process.execPath, args);
  const text = readFileSync(unit, "utf8");
  for (const section of ["Unit", "Service", "Install"])
    assert.equal(text.split("[" + section + "]").length, 2);
  assert.match(
    text,
    /^ExecStart="[^"\n]+" "[^"\n]+\/packages\/bridge\/dist\/bin\/orchbee-bridge\.js" "up" "--mode" "tailscale-serve" .*"--no-qr"$/m,
  );
  assert(
    text.includes('"/tmp/test %%u $$HOME/orchbee"') &&
      text.includes("WantedBy=default.target") &&
      text.includes("UMask=0077"),
  );
  assert.throws(() => execFileSync(process.execPath, args, { stdio: "pipe" }));
  if (process.platform === "linux")
    execFileSync("systemd-analyze", ["verify", unit]);
  if (process.platform === "darwin") {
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
  }
} finally {
  rmSync(dir, { recursive: true, force: true });
}
console.log("Protocol fixtures, offline terminal and service definitions OK");
