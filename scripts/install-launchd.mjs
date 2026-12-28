import { parseArgs } from "node:util";
import { execFileSync } from "node:child_process";
import {
  accessSync,
  constants,
  mkdirSync,
  lstatSync,
  readdirSync,
  chmodSync,
  realpathSync,
  writeFileSync,
} from "node:fs";
import { dirname, join, resolve } from "node:path";
import { homedir } from "node:os";
import { bindHost } from "../packages/bridge/dist/http/bind.js";
import { DeviceScope } from "../packages/protocol/dist/index.js";

const str = { type: "string" },
  flag = { type: "boolean" };
const { values: v } = parseArgs({
  options: {
    host: str,
    port: str,
    session: str,
    "orchbee-bin": str,
    "data-dir": str,
    "max-scopes": str,
    "auto-tailscale": flag,
    caffeinate: flag,
    "dry-run": flag,
    output: str,
  },
});
if (v.output && !v["dry-run"]) throw Error("--output requires --dry-run");
if (v.host && v["auto-tailscale"]) throw Error("Choose one host source");
const run = (bin, args) => execFileSync(bin, args, { encoding: "utf8" }).trim();
const host = bindHost(
  v["auto-tailscale"] ? run("tailscale", ["ip", "-4"]) : v.host,
);
const port = Number(v.port ?? 9443);
const scopes = DeviceScope.array().parse(
  (v["max-scopes"] ?? "read").split(","),
);
if (
  !Number.isInteger(port) ||
  port < 1 ||
  port > 65535 ||
  !scopes.includes("read") ||
  v.session === "" ||
  v.session?.startsWith("-")
)
  throw Error("Invalid port, scopes or session");
const label = "com.orchbee.mobile-bridge";
const agents = join(homedir(), "Library/LaunchAgents");
const plist = join(agents, label + ".plist");
const data = resolve(
  v["data-dir"] ?? join(homedir(), ".orchbee-mobile-bridge"),
);
const bin = resolve(v["orchbee-bin"] ?? run("/usr/bin/which", ["orchbee"]));
const bridge = resolve(
  import.meta.dirname,
  "../packages/bridge/dist/bin/orchbee-bridge.js",
);
accessSync(bridge, constants.R_OK);
if (!v["dry-run"]) accessSync(bin, constants.X_OK);
const job = {
  Label: label,
  ProgramArguments: [
    ...(v.caffeinate ? ["/usr/bin/caffeinate", "-i"] : []),
    process.execPath,
    bridge,
    "serve",
    "--host",
    host,
    "--port",
    String(port),
    "--session",
    v.session ?? "default",
    "--orchbee-bin",
    bin,
    "--data-dir",
    data,
    "--max-scopes",
    scopes.join(","),
  ],
  RunAtLoad: true,
  KeepAlive: true,
  ThrottleInterval: 10,
  EnvironmentVariables: {
    PATH: dirname(process.execPath) + ":/usr/bin:/bin:/usr/sbin:/sbin",
  },
  StandardOutPath: join(data, "bridge.log"),
  StandardErrorPath: join(data, "bridge.err"),
};
const xml = execFileSync(
  "/usr/bin/plutil",
  ["-convert", "xml1", "-o", "-", "-"],
  { input: JSON.stringify(job) },
);
if (v["dry-run"]) {
  if (v.output) {
    const parent = realpathSync(dirname(v.output));
    if (parent.split("/").includes("LaunchAgents"))
      throw Error("Choose a temporary directory");
    writeFileSync(v.output, xml, { flag: "wx", mode: 0o600 });
  } else process.stdout.write(xml);
} else {
  mkdirSync(agents, { recursive: true });
  mkdirSync(data, { recursive: true, mode: 0o700 });
  const stat = lstatSync(data);
  const entries = readdirSync(data);
  if (
    !stat.isDirectory() ||
    stat.uid !== process.getuid() ||
    (entries.length && !entries.includes("bridge.sqlite")) ||
    entries.some((f) => !lstatSync(join(data, f)).isFile())
  )
    throw Error("Choose a dedicated, user-owned Bridge directory");
  chmodSync(data, 0o700);
  writeFileSync(plist, xml, { flag: "wx", mode: 0o600 });
  run("/bin/launchctl", ["bootstrap", "gui/" + process.getuid(), plist]);
}
