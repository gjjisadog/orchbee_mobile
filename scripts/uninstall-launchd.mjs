import { parseArgs } from "node:util";
import { execFileSync, spawnSync } from "node:child_process";
import {
  existsSync,
  lstatSync,
  readdirSync,
  rmdirSync,
  unlinkSync,
} from "node:fs";
import { join, resolve } from "node:path";
import { homedir } from "node:os";

const flag = { type: "boolean" };
const { values: v } = parseArgs({
  options: {
    "dry-run": flag,
    "purge-data": flag,
    "data-dir": { type: "string" },
  },
});
const label = "com.orchbee.mobile-bridge";
const plist = join(homedir(), "Library/LaunchAgents", label + ".plist");
const target = "gui/" + process.getuid() + "/" + label;
const dry = v["dry-run"];
let data = resolve(v["data-dir"] ?? join(homedir(), ".orchbee-mobile-bridge"));
if (existsSync(plist)) {
  if (!lstatSync(plist).isFile()) throw Error("Unexpected agent file");
  const job = JSON.parse(
    execFileSync("/usr/bin/plutil", ["-convert", "json", "-o", "-", plist]),
  );
  const args = job.ProgramArguments;
  const index = args.indexOf("--data-dir");
  if (
    job.Label !== label ||
    !args[args.indexOf("serve") - 1]?.endsWith(
      "/packages/bridge/dist/bin/orchbee-bridge.js",
    ) ||
    index < 0 ||
    !args[index + 1]?.startsWith("/")
  )
    throw Error("Unexpected agent definition");
  if (v["data-dir"] && data !== args[index + 1])
    throw Error("Data directory mismatch");
  data = args[index + 1];
  console.log("Remove", plist);
  if (!dry) {
    if (spawnSync("/bin/launchctl", ["print", target]).status === 0)
      execFileSync("/bin/launchctl", ["bootout", target]);
    unlinkSync(plist);
  }
}
if (v["purge-data"] && existsSync(data)) {
  const files = new Set([
    "bridge.sqlite",
    "runtime.json",
    "bridge.sqlite-shm",
    "bridge.sqlite-wal",
    "bridge.sqlite-journal",
    "cert.pem",
    "key.pem",
    "bridge.log",
    "bridge.err",
  ]);
  if (
    !lstatSync(data).isDirectory() ||
    !existsSync(join(data, "bridge.sqlite")) ||
    readdirSync(data).some(
      (f) => !files.has(f) || !lstatSync(join(data, f)).isFile(),
    )
  )
    throw Error("Refusing to purge an unrecognized or shared directory");
  console.log("Purge", data);
  if (!dry) {
    for (const f of readdirSync(data))
      if (files.has(f)) unlinkSync(join(data, f));
    rmdirSync(data);
  }
} else console.log("Keep", data);
