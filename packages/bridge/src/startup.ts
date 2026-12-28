import { existsSync, statSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { inspectTailscale, run, type Command } from "./tailscale.js";

export class StartupError extends Error {}
export function selectMode(
  mode: string,
  port: number,
  tailscale?: ReturnType<typeof inspectTailscale>,
) {
  if (mode === "local")
    return { label: "Local (SPKI Pinning)", host: "127.0.0.1", port };
  const { running, httpsEnabled, ipv4, dnsName } =
    tailscale ?? inspectTailscale();
  if (!running)
    throw new StartupError(
      "Tailscale 未运行，请执行 tailscale up 或使用 up --mode local",
    );
  if (
    mode === "tailscale-serve" ||
    (mode === "auto" && httpsEnabled && dnsName)
  ) {
    if (!httpsEnabled || !dnsName)
      throw new StartupError(
        "请在 Tailscale 管理页启用 MagicDNS 和 HTTPS，或使用 --mode tailscale-ip",
      );
    return {
      label: "Tailscale Serve (HTTPS CA)",
      host: "127.0.0.1",
      port: 0,
      localHttpProxy: true,
      publicOrigin: "https://" + dnsName + ":" + port,
      tlsMode: "ca" as const,
    };
  }
  if ((mode === "auto" || mode === "tailscale-ip") && ipv4)
    return { label: "Tailscale IP (SPKI Pinning)", host: ipv4, port };
  throw new StartupError(
    "检查 --mode 和 tailscale ip -4，或使用 up --mode local",
  );
}
export function sessionReady(bin: string, name: string, command = run) {
  try {
    const rows = JSON.parse(
      command(bin, ["session", "list", "--format", "json"]),
    ).result.sessions;
    return (
      Array.isArray(rows) &&
      rows.some(
        (s) =>
          typeof s?.name === "string" &&
          s.name.toLowerCase() === name.toLowerCase() &&
          s.running === true,
      )
    );
  } catch {
    return false;
  }
}
export function doctor(
  bin: string | undefined,
  session: string,
  dir: string,
  command: Command = run,
) {
  const lines: string[] = [];
  function item(ok: boolean, label: string, fix: string) {
    lines.push((ok ? "[OK] " : "[!] ") + label + (ok ? "" : " — " + fix));
  }
  function version(exe: string, arg: string) {
    try {
      return command(exe, [arg])
        .split("\n")[0]
        ?.replace(/\p{Cc}/gu, "");
    } catch {
      return undefined;
    }
  }
  const versionText = bin && version(bin, "--version");
  item(
    !!versionText,
    "Orchbee " + (bin ?? "") + " " + (versionText ?? ""),
    "设置 ORCHBEE_BIN，检查 command -v orchbee",
  );
  item(
    !!bin && sessionReady(bin, session, command),
    "Session " + session,
    "检查 orchbee session list，启动 orchbee --session '" +
      session.replaceAll("'", "'\\''") +
      "' server start",
  );
  const t = inspectTailscale(command);
  item(
    t.running,
    "Tailscale " + (!t.installed ? "未安装" : t.running ? "运行中" : "未运行"),
    t.installed ? "tailscale up" : "安装 Tailscale 或使用 up --mode local",
  );
  item(!!t.ipv4, "IPv4 " + (t.ipv4 ?? ""), "tailscale ip -4");
  item(t.magicDnsEnabled, "MagicDNS", "在 Tailscale DNS 管理页启用 MagicDNS");
  item(
    t.httpsEnabled,
    "HTTPS CertDomains " + (t.dnsName ?? ""),
    "启用 HTTPS 或使用 up --mode tailscale-ip",
  );
  const openssl = version("openssl", "version");
  item(!!openssl, openssl ?? "OpenSSL", "安装 OpenSSL 后执行 openssl version");
  const file = join(dir, "bridge.sqlite");
  try {
    const ok =
      existsSync(dir) &&
      statSync(dir).isDirectory() &&
      (statSync(dir).mode & 0o077) === 0;
    let count = 0;
    if (existsSync(file)) {
      const db = new DatabaseSync(file, { readOnly: true });
      try {
        count = Number(
          db
            .prepare(
              "SELECT count(*) AS n FROM devices WHERE revokedAt IS NULL AND expiresAt>?",
            )
            .get(new Date().toISOString())?.n,
        );
      } finally {
        db.close();
      }
    }
    item(
      ok,
      "数据目录 " + dir + "，有效配对设备 " + count,
      "首次启动将创建目录，请确认专用目录权限为 0700",
    );
  } catch {
    item(false, "数据目录 " + dir, "检查 --data-dir 和读取权限");
  }
  return lines;
}
