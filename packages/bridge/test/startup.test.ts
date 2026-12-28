import { execFileSync, spawn } from "node:child_process";
import { once } from "node:events";
import {
  existsSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
  mkdirSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { afterEach, beforeEach, it, expect, vi } from "vitest";
import { parsePairingInput, PairingQrV1 } from "@orchbee-mobile/protocol";
import { serve } from "../src/index.js";
import { readRuntime } from "../src/http/runtime.js";
import {
  detectOrchbeeBin,
  inspectTailscale,
  enableTailscaleServe,
} from "../src/tailscale.js";
import { doctor, selectMode } from "../src/startup.js";
import { mock, opened } from "./mock.js";

const status = {
  BackendState: "Running",
  Self: {
    DNSName: "test.example.ts.net.",
    TailscaleIPs: ["100.70.1.2", "fd7a:115c:a1e0::1"],
  },
  CurrentTailnet: { MagicDNSEnabled: true },
  CertDomains: ["test.example.ts.net"],
};
const info = inspectTailscale(() => JSON.stringify(status));
const sessions = { result: { sessions: [{ name: "test", running: true }] } };
let dir: string;
beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), "bridge-start-"));
});
afterEach(() => {
  vi.unstubAllEnvs();
  rmSync(dir, { recursive: true, force: true });
});
it("detects executable, network state and fails closed without a VPN", () => {
  vi.stubEnv("ORCHBEE_BIN", process.execPath);
  expect(detectOrchbeeBin()).toBe(process.execPath);
  expect(info).toEqual({
    installed: true,
    running: true,
    ipv4: "100.70.1.2",
    dnsName: "test.example.ts.net",
    magicDnsEnabled: true,
    httpsEnabled: true,
  });
  expect(
    inspectTailscale(() => {
      throw Object.assign(Error(), { code: "ENOENT" });
    }).installed,
  ).toBe(false);
  expect(inspectTailscale(() => "{").running).toBe(false);
  expect(
    inspectTailscale(() =>
      JSON.stringify({
        ...status,
        Self: { DNSName: "invalid/host", TailscaleIPs: ["100.128.0.1"] },
      }),
    ).ipv4,
  ).toBeUndefined();
  expect(selectMode("auto", 9443, info)).toMatchObject({
    localHttpProxy: true,
    host: "127.0.0.1",
    publicOrigin: "https://test.example.ts.net:9443",
    tlsMode: "ca",
  });
  expect(
    selectMode("auto", 9443, { ...info, httpsEnabled: false }),
  ).toMatchObject({ host: info.ipv4, port: 9443 });
  expect(selectMode("tailscale-ip", 9443, info).host).toBe(info.ipv4);
  expect(() =>
    selectMode("tailscale-serve", 9443, { ...info, httpsEnabled: false }),
  ).toThrow();
  expect(() => selectMode("auto", 9443, { ...info, running: false })).toThrow(
    /local/,
  );
  expect(selectMode("local", 9443, { ...info, running: false }).host).toBe(
    "127.0.0.1",
  );
});
it("owns only the verified mapping, refuses pre-existing ports and never resets", () => {
  let target = "";
  const cmd = vi.fn((bin: string, args: string[]) => {
    expect(bin).toBe("tailscale");
    if (args[1] === "status")
      return JSON.stringify(
        target
          ? {
              TCP: { 9443: { HTTPS: true } },
              Web: {
                "test.example.ts.net:9443": {
                  Handlers: { "/": { Proxy: target } },
                },
              },
            }
          : {},
      );
    if (args.includes("off")) target = "";
    else target = args.at(-1)!;
    return "";
  });
  const stop = enableTailscaleServe(9443, 31000, cmd);
  expect(cmd).toHaveBeenCalledWith("tailscale", [
    "serve",
    "--bg",
    "--https=9443",
    "http://127.0.0.1:31000",
  ]);
  expect(() => enableTailscaleServe(9443, 31000, cmd)).toThrow();
  stop();
  stop();
  expect(cmd).toHaveBeenCalledWith("tailscale", [
    "serve",
    "--bg",
    "--https=9443",
    "off",
  ]);
  const other = enableTailscaleServe(9443, 31000, cmd);
  target = "http://127.0.0.1:31001";
  other();
  expect(target).toContain("31001");
  expect(cmd.mock.calls.filter(([, a]) => a.includes("off"))).toHaveLength(1);
  expect(() => enableTailscaleServe(9443, 31000, () => "{}")).toThrow();
  expect(() =>
    enableTailscaleServe(9443, 31000, () =>
      JSON.stringify({ AllowFunnel: { "host:9443": true } }),
    ),
  ).toThrow();
});
it("doctor is read-only and gives fixes when binaries are missing", () => {
  const data = join(dir, "absent");
  const lines = doctor("/tmp/orchbee", "test", data, (bin, args) =>
    args[0] === "session"
      ? JSON.stringify(sessions)
      : bin === "tailscale"
        ? JSON.stringify(status)
        : "test version",
  );
  expect(lines.slice(0, -1).every((l) => l.startsWith("[OK]"))).toBe(true);
  expect(
    doctor(undefined, "test", data, () => {
      throw Error();
    }).join(" "),
  ).toMatch(/ORCHBEE_BIN.*tailscale.*openssl/);
  expect(existsSync(data)).toBe(false);
});
const cli = resolve("dist/bin/orchbee-bridge.js");
const local = (...args: string[]) =>
  execFileSync(process.execPath, [cli, ...args, "--data-dir", dir], {
    encoding: "utf8",
    stdio: "pipe",
  });
it("forbids plaintext off IPv4 loopback and issues CA links without any local key", async () => {
  const { runner } = mock((c) => c.send(opened));
  const config = {
    port: 0,
    dataDir: dir,
    localHttpProxy: true,
    publicOrigin: "https://bridge.example.test",
    hostLabel: "Test Node",
  };
  for (const host of ["::1", "0.0.0.0", "100.64.0.1", "192.168.0.1"])
    await expect(
      serve(runner, { ...config, host, allowLan: true }),
    ).rejects.toThrow();
  await expect(serve(runner, { ...config, tlsMode: "spki" })).rejects.toThrow();
  const b = await serve(runner, config);
  try {
    expect(statSync(join(dir, "runtime.json")).mode & 0o777).toBe(0o600);
    expect(existsSync(join(dir, "key.pem"))).toBe(false);
    const link = local("pair", "--no-qr").trim().split("\n").at(-1)!;
    const p = parsePairingInput(link);
    expect(p).toMatchObject({
      origin: config.publicOrigin,
      hostLabel: config.hostLabel,
      tlsMode: "ca",
    });
    expect(p.spkiSha256).toBeUndefined();
    expect(() => local("pair", "--legacy-json")).toThrow();
    const res = await fetch("http://127.0.0.1:" + b.localPort + "/v1/pair", {
      method: "POST",
      body: JSON.stringify({ code: p.code, deviceName: "Device" }),
    });
    expect(res.status).toBe(200);
    expect(local("doctor", "--orchbee-bin", "/usr/bin/false")).toContain(
      "有效配对设备 1",
    );
  } finally {
    await b.stop();
  }
});
it("preserves direct TLS v1 output and v2 pin across CLI processes", async () => {
  const b = await serve(mock((c) => c.send(opened)).runner, {
    port: 0,
    dataDir: dir,
  });
  try {
    const old = PairingQrV1.parse(
      JSON.parse(local("pair", "--legacy-json", "--no-qr").split("\n")[1]!),
    );
    const p = parsePairingInput(local("pair", "--no-qr").split("\n")[1]!);
    expect(p).toMatchObject({
      tlsMode: "spki",
      spkiSha256: old.spkiSha256,
      origin: b.origin,
    });
  } finally {
    await b.stop();
  }
});
it("runs auto up with isolated fake commands and removes only its temporary proxy on SIGTERM", async () => {
  const bin = join(dir, "orchbee"),
    state = join(dir, "mapping");
  writeFileSync(
    bin,
    `#!${process.execPath}
 if(process.argv.includes('events')){console.log(JSON.stringify(${JSON.stringify(opened)}));setInterval(()=>{},10000)}
 else console.log(JSON.stringify(${JSON.stringify(sessions)}))`,
    { mode: 0o700 },
  );
  writeFileSync(
    join(dir, "tailscale"),
    `#!${process.execPath}
 const fs=require('node:fs'),state=${JSON.stringify(state)}
 const args=process.argv.slice(2)
 if(args[0]==='status')console.log(JSON.stringify(${JSON.stringify(status)}))
 else if(args[1]==='status')console.log(fs.existsSync(state)?fs.readFileSync(state,'utf8'):'{}')
 else if(args.includes('off'))fs.unlinkSync(state)
 else fs.writeFileSync(state,JSON.stringify({TCP:{9443:{HTTPS:true}},Web:{'test.example.ts.net:9443':{Handlers:{'/':{Proxy:args.at(-1)}}}}}))
 `,
    { mode: 0o700 },
  );
  const data = join(dir, "data");
  const child = spawn(
    process.execPath,
    [cli, "up", "--session", "test", "--write", "--data-dir", data, "--no-qr"],
    { env: { ...process.env, INVOCATION_ID: "", PATH: dir, ORCHBEE_BIN: bin } },
  );
  let out = "";
  child.stdout.on("data", (c) => (out += c));
  const exited = once(child, "exit");
  try {
    await vi.waitFor(() => expect(out.includes("orchbee://pair?")).toBe(true), {
      timeout: 4000,
    });
    expect(readRuntime(data)).toMatchObject({
      tlsMode: "ca",
      maxScopes: ["read", "write"],
    });
    expect(existsSync(state)).toBe(true);
  } finally {
    child.kill("SIGTERM");
    await exited;
  }
  expect(existsSync(state)).toBe(false);
}, 10000);
it("systemd dry runs escape specifiers and reject foreign files or real service paths", () => {
  const run = (script: string, ...args: string[]) =>
    execFileSync(
      process.execPath,
      [
        resolve("../../scripts/" + script + "-systemd.mjs"),
        "--dry-run",
        ...args,
      ],
      { stdio: "pipe", encoding: "utf8", env: { ...process.env, HOME: dir } },
    );
  const file = join(dir, "test.service");
  run(
    "install",
    "--mode",
    "tailscale-ip",
    "--output",
    file,
    "--session",
    "%u $HOME",
  );
  expect(readFileSync(file, "utf8")).toContain('"%%u $$HOME"');
  expect(() => run("install", "--output", file)).toThrow();
  expect(() => run("install", "--session", "x\nExecStart=bad")).toThrow();
  expect(run("install", "--auto-tailscale")).toContain('"--mode" "auto"');
  const units = join(dir, ".config/systemd/user");
  mkdirSync(units, { recursive: true });
  const unit = join(units, "orchbee-mobile-bridge.service");
  expect(() => run("install", "--output", unit)).toThrow();
  writeFileSync(unit, "foreign");
  expect(() => run("uninstall")).toThrow();
  expect(readFileSync(unit, "utf8")).toBe("foreign");
});
