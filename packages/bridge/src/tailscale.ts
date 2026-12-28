import { execFileSync } from "node:child_process";
import { accessSync, constants, statSync } from "node:fs";
import { homedir } from "node:os";
import { join, delimiter, isAbsolute } from "node:path";
import { z } from "zod";
import { bindHost } from "./http/bind.js";

export type Command = (bin: string, args: string[]) => string;
export const run: Command = (bin, args) =>
  execFileSync(bin, args, {
    shell: false,
    encoding: "utf8",
    stdio: "pipe",
    timeout: 15000,
    env: Object.fromEntries(
      Object.entries(process.env).filter(([k]) => !k.startsWith("ORCHBEE_")),
    ),
  }).trim();
export function detectOrchbeeBin() {
  for (const file of [
    process.env.ORCHBEE_BIN,
    join(homedir(), ".local/bin/orchbee"),
    join(homedir(), ".local/share/orchbee/bin/orchbee"),
    "/Applications/Orchbee.app/Contents/Resources/cohort/orchbee",
    ...(process.env.PATH ?? "")
      .split(delimiter)
      .map((dir) => join(dir, "orchbee")),
  ]) {
    if (!file || !isAbsolute(file)) continue;
    try {
      accessSync(file, constants.X_OK);
      if (statSync(file).isFile()) return file;
    } catch {}
  }
}
const status = z.object({
  BackendState: z.string(),
  Self: z
    .object({
      DNSName: z.string().optional(),
      TailscaleIPs: z.array(z.string()).nullish(),
      Online: z.boolean().optional(),
    })
    .nullish(),
  TailscaleIPs: z.array(z.string()).nullish(),
  CurrentTailnet: z
    .object({ MagicDNSEnabled: z.boolean().optional() })
    .nullish(),
  CertDomains: z.array(z.string().min(1)).nullish(),
});
export function inspectTailscale(command = run) {
  const offline = {
    installed: true,
    running: false,
    ipv4: undefined,
    dnsName: undefined,
    magicDnsEnabled: false,
    httpsEnabled: false,
  };
  try {
    const s = status.parse(
      JSON.parse(command("tailscale", ["status", "--json"])),
    );
    const name = s.Self?.DNSName?.replace(/\.$/, "");
    const dnsName =
      name && z.hostname().safeParse(name).success ? name : undefined;
    const ipv4 = (s.Self?.TailscaleIPs ?? s.TailscaleIPs ?? []).find((ip) => {
      try {
        return ip.startsWith("100.") && bindHost(ip) === ip;
      } catch {
        return false;
      }
    });
    return {
      installed: true,
      running: s.BackendState === "Running" && s.Self?.Online !== false,
      ipv4,
      dnsName,
      magicDnsEnabled: s.CurrentTailnet?.MagicDNSEnabled === true,
      httpsEnabled: !!s.CertDomains?.length,
    };
  } catch (e) {
    return {
      ...offline,
      installed: (e as NodeJS.ErrnoException).code !== "ENOENT",
    };
  }
}

const port = z.int().min(1).max(65535);
const map = z.record(z.string(), z.unknown()).nullish();
const config = z.object({
  TCP: map,
  Web: map,
  AllowFunnel: map,
  Foreground: map,
});
function mapping(httpsPort: number, command: Command) {
  const current = config.parse(
    JSON.parse(command("tailscale", ["serve", "status", "--json"])) ?? {},
  );
  const onPort = (key: string) => key.endsWith(":" + httpsPort);
  const hosts = Object.keys(current.Web ?? {}).filter(onPort);
  if (
    Object.keys(current.AllowFunnel ?? {}).some(onPort) ||
    Object.values(current.Foreground ?? {}).some((f) => {
      const c = config.parse(f);
      return c.TCP?.[httpsPort] || Object.keys(c.Web ?? {}).some(onPort);
    })
  )
    return "occupied";
  const tcp = current.TCP?.[httpsPort];
  if (!tcp && !hosts.length) return undefined;
  if (
    hosts.length !== 1 ||
    !z.strictObject({ HTTPS: z.literal(true) }).safeParse(tcp).success
  )
    return "occupied";
  const web = z
    .object({
      Handlers: z.strictObject({ "/": z.object({ Proxy: z.string() }) }),
    })
    .safeParse(current.Web?.[hosts[0]!]);
  return web.data?.Handlers["/"].Proxy.replace(/\/$/, "") ?? "occupied";
}
export function disableTailscaleServe(httpsPort: number, command = run) {
  command("tailscale", [
    "serve",
    "--bg",
    "--https=" + port.parse(httpsPort),
    "off",
  ]);
}
export function enableTailscaleServe(
  httpsPort: number,
  localPort: number,
  command = run,
) {
  port.parse(httpsPort);
  const target = "http://127.0.0.1:" + port.parse(localPort);
  if (mapping(httpsPort, command) !== undefined)
    throw Error("Serve port occupied");
  let active = true;
  const cleanup = () => {
    if (!active) return;
    if (mapping(httpsPort, command) === target)
      disableTailscaleServe(httpsPort, command);
    active = false;
  };
  try {
    command("tailscale", ["serve", "--bg", "--https=" + httpsPort, target]);
    if (mapping(httpsPort, command) !== target)
      throw Error("Serve mapping mismatch");
    return cleanup;
  } catch (e) {
    cleanup();
    throw e;
  }
}
