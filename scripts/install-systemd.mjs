import { parseArgs } from "node:util";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  accessSync,
  constants,
  lstatSync,
  mkdirSync,
  readdirSync,
  realpathSync,
  writeFileSync,
  existsSync,
} from "node:fs";
import { dirname, join, resolve } from "node:path";
import { homedir } from "node:os";
import { DeviceScope } from "../packages/protocol/dist/index.js";
import { detectOrchbeeBin } from "../packages/bridge/dist/tailscale.js";

const str = { type: "string" },
  flag = { type: "boolean" };
const { values: v } = parseArgs({
  options: {
    mode: str,
    "auto-tailscale": flag,
    port: str,
    session: str,
    "orchbee-bin": str,
    "data-dir": str,
    "max-scopes": str,
    "dry-run": flag,
    output: str,
  },
});
const dry = v["dry-run"];
if (v.output && !dry) throw Error("--output requires --dry-run");
if (!dry && process.platform !== "linux")
  throw Error("Linux user services only");
if (v.mode && v["auto-tailscale"])
  throw Error("Select --mode or --auto-tailscale");
const mode = v.mode ?? "auto",
  session = v.session ?? "default",
  port = Number(v.port ?? 9443);
const scopes = DeviceScope.array().parse(
  (v["max-scopes"] ?? "read").split(","),
);
if (
  !["auto", "tailscale-ip", "tailscale-serve"].includes(mode) ||
  !Number.isInteger(port) ||
  port < 1 ||
  port > 65535 ||
  !session ||
  session.startsWith("-") ||
  !scopes.includes("read")
)
  throw Error("Invalid mode, port, session or scopes");
const data = resolve(
  v["data-dir"] ?? join(homedir(), ".orchbee-mobile-bridge"),
);
const bin = v["orchbee-bin"] ? resolve(v["orchbee-bin"]) : detectOrchbeeBin();
if (!bin && !dry) throw Error("Set --orchbee-bin");
const bridge = resolve(
  import.meta.dirname,
  "../packages/bridge/dist/bin/orchbee-bridge.js",
);
accessSync(bridge, constants.R_OK);
if (!dry) accessSync(bin, constants.X_OK);
const unit = "orchbee-mobile-bridge.service";
const dir = join(homedir(), ".config/systemd/user");
function quote(value) {
  if (/\p{Cc}/u.test(value)) throw Error("Control characters are not allowed");
  return (
    '"' +
    value
      .replaceAll("\\", "\\\\")
      .replaceAll('"', '\\"')
      .replaceAll("%", "%%")
      .replaceAll("$", () => "$$") +
    '"'
  );
}
const args = [
  process.execPath,
  bridge,
  "up",
  "--mode",
  mode,
  "--port",
  String(port),
  "--session",
  session,
  "--orchbee-bin",
  bin ?? "/usr/bin/orchbee",
  "--data-dir",
  data,
  "--max-scopes",
  scopes.join(","),
  "--no-qr",
];
const body = `[Unit]
Description=Orchbee Mobile Bridge
After=network-online.target

[Service]
Type=simple
Environment="PATH=/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
ExecStart=${args.map(quote).join(" ")}
Restart=on-failure
RestartSec=10
TimeoutStopSec=45
UMask=0077
StandardOutput=null

[Install]
WantedBy=default.target
`;
const contents =
  "# orchbee-mobile-bridge " +
  createHash("sha256").update(body).digest("hex") +
  "\n" +
  body;
if (dry) {
  if (v.output) {
    const parent = realpathSync(dirname(v.output));
    if (
      parent
        .split("/")
        .some((part) => ["systemd", "LaunchAgents", ".orchbee"].includes(part))
    )
      throw Error("Choose a temporary directory");
    writeFileSync(v.output, contents, { mode: 0o600, flag: "wx" });
  } else process.stdout.write(contents);
} else {
  if (data.split("/").includes(".orchbee"))
    throw Error("Use a dedicated Bridge directory");
  const uid = process.getuid();
  for (const path of [data, dir]) {
    let parent = path;
    while (!existsSync(parent)) parent = dirname(parent);
    if (realpathSync(parent) !== parent) throw Error("Unexpected symlink");
    if (
      existsSync(path) &&
      (!lstatSync(path).isDirectory() || lstatSync(path).uid !== uid)
    )
      throw Error("Expected user-owned directory");
  }
  if (existsSync(data)) {
    const files = readdirSync(data);
    if (
      (files.length && !files.includes("bridge.sqlite")) ||
      files.some((f) => !lstatSync(join(data, f)).isFile())
    )
      throw Error("Expected dedicated Bridge directory");
  }
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, unit), contents, { flag: "wx", mode: 0o600 });
  const run = (...args) =>
    execFileSync("systemctl", ["--user", ...args], { stdio: "inherit" });
  run("daemon-reload");
  run("enable", "--now", unit);
}
