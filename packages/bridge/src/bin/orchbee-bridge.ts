#!/usr/bin/env node
import { parseArgs } from "node:util";
import qr from "qrcode-terminal";
import {
  DeviceScope,
  StartAgentRequest,
  TlsMode,
  encodePairingUri,
} from "@orchbee-mobile/protocol";
import { Runner } from "../cli/runner.js";
import { serve } from "../http/server.js";
import { Store, defaultDir } from "../http/store.js";
import { readRuntime, Runtime } from "../http/runtime.js";
import { loadTls, fingerprint } from "../http/tls.js";
import { detectOrchbeeBin, enableTailscaleServe } from "../tailscale.js";
import { doctor, selectMode, sessionReady, StartupError } from "../startup.js";

async function main() {
  const str = { type: "string" } as const,
    flag = { type: "boolean" } as const;
  const {
    positionals: [command, sub, id, ...extra],
    values: v,
  } = parseArgs({
    allowPositionals: true,
    options: {
      host: str,
      port: str,
      session: str,
      "orchbee-bin": str,
      "data-dir": str,
      "allow-lan": flag,
      "max-scopes": str,
      "allowed-programs": str,
      origin: str,
      scopes: str,
      mode: str,
      "local-http-proxy": flag,
      "tls-mode": str,
      "public-origin": str,
      "host-label": str,
      "no-qr": flag,
      "legacy-json": flag,
      write: flag,
    },
  });
  if (extra.length) throw Error();
  const session = v.session ?? "default",
    dataDir = v["data-dir"] ?? defaultDir();
  if (!session || /^[-]|\p{Cc}/u.test(session)) throw Error();
  const parseScopes = (s: string) => DeviceScope.array().parse(s.split(","));
  const maxScopes = parseScopes(
    v["max-scopes"] ?? (v.write ? "read,write" : "read"),
  );
  function display(store: Store, runtime: Runtime) {
    const scopes = v.scopes
      ? parseScopes(v.scopes)
      : command === "up"
        ? runtime.maxScopes
        : maxScopes;
    if (scopes.some((s) => !runtime.maxScopes.includes(s)))
      throw new StartupError("请求权限超出 --max-scopes");
    if (v["legacy-json"] && runtime.tlsMode !== "spki")
      throw new StartupError("v1 JSON 必须使用 SPKI，CA 模式请使用 v2 链接");
    const { qr: payload, legacy } = store.issueV2(runtime, scopes);
    const text = v["legacy-json"]
      ? JSON.stringify(legacy)
      : encodePairingUri(payload);
    console.log("权限 " + scopes.join(",") + " · 一次性配对，有效期 120 秒");
    if (!v["no-qr"]) qr.generate(text, { small: true });
    console.log(text);
    if (v["legacy-json"]) console.log("sha256/" + payload.spkiSha256);
  }
  if (["serve", "up", "doctor"].includes(command ?? "") && !sub) {
    const bin = v["orchbee-bin"] ?? detectOrchbeeBin();
    if (command === "doctor") {
      for (const line of doctor(bin, session, dataDir)) console.log(line);
      return;
    }
    if (!bin)
      throw new StartupError(
        "未找到 orchbee，请设置 ORCHBEE_BIN 或 --orchbee-bin",
      );
    const port = Number(v.port ?? 9443);
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw Error();
    const up = command === "up";
    if (
      up &&
      (v.host || v["local-http-proxy"] || v["tls-mode"] || v["public-origin"])
    )
      throw new StartupError("up 使用 --mode 选址，手动反代请使用 serve");
    const mode = up ? selectMode(v.mode ?? "auto", port) : undefined;
    if (up && !sessionReady(bin, session))
      throw new StartupError(
        "目标 Session 未就绪，请执行 orchbee-bridge doctor --session " +
          session,
      );
    const bridge = await serve(new Runner(bin, session), {
      dataDir,
      deferRuntime: up,
      maxScopes,
      ...(v["host-label"] !== undefined ? { hostLabel: v["host-label"] } : {}),
      ...(mode ?? {
        host: v.host ?? "127.0.0.1",
        port,
        allowLan: v["allow-lan"] ?? false,
        localHttpProxy: v["local-http-proxy"] ?? false,
        ...(v["public-origin"] ? { publicOrigin: v["public-origin"] } : {}),
        ...(v["tls-mode"] ? { tlsMode: TlsMode.parse(v["tls-mode"]) } : {}),
      }),
      ...(v["allowed-programs"]
        ? {
            allowedPrograms: StartAgentRequest.shape.program
              .array()
              .parse(v["allowed-programs"].split(",")),
          }
        : {}),
    });
    let cleanup: (() => void) | undefined,
      stopping = false;
    const stdin = process.stdin;
    const stop = async () => {
      if (stopping) return;
      stopping = true;
      if (up && stdin.isTTY) {
        stdin.setRawMode(false);
        stdin.pause();
      }
      try {
        cleanup?.();
      } catch {
        console.error("清理失败，请检查 tailscale serve status");
        process.exitCode = 1;
      }
      await bridge.stop();
    };
    process.once("SIGINT", stop);
    process.stdout.on("error", stop);
    process.once("SIGTERM", stop);
    process.once("SIGHUP", stop);
    if (!mode) return;
    try {
      if (!bridge.hub.ready)
        throw new StartupError("事件订阅未就绪，请运行 orchbee-bridge doctor");
      if (mode.localHttpProxy) {
        try {
          cleanup = enableTailscaleServe(port, bridge.localPort);
        } catch {
          throw new StartupError(
            "Serve 启用或核验失败，请检查 tailscale serve status，尝试其他 --port 或 --mode tailscale-ip",
          );
        }
      }
      bridge.publishRuntime();
      console.log(mode.label + " · " + bridge.origin + " · Session " + session);
      const pair = () => display(bridge.store, bridge.runtime);
      // Unattended services must never write pairing secrets to the journal.
      if (!(v["no-qr"] && !stdin.isTTY && process.env.INVOCATION_ID)) pair();
      if (stdin.isTTY) {
        console.log("[p] 刷新二维码  [d] 查看设备  [q] / Ctrl+C 安全退出");
        stdin.setRawMode(true);
        stdin.on("data", (chunk) => {
          if (stopping) return;
          try {
            switch (chunk.toString()) {
              case "p":
                pair();
                break;
              case "d":
                console.log(JSON.stringify(bridge.store.list()));
                break;
              case "q":
              case "\u0003":
                void stop();
            }
          } catch {
            console.error("操作失败，请运行 doctor");
          }
        });
      }
    } catch (e) {
      await stop();
      throw e;
    }
    return;
  }
  const store = new Store(dataDir);
  try {
    if (command === "devices" && sub === "list" && !id)
      console.log(JSON.stringify(store.list()));
    else if (command === "devices" && sub === "revoke" && id) store.revoke(id);
    else if (command === "cert" && sub === "fingerprint" && !id)
      console.log("sha256/" + fingerprint(loadTls(store.dir).cert));
    else if (command === "pair" && !sub) {
      const runtime = readRuntime(dataDir);
      display(
        store,
        Runtime.parse({
          origin:
            v.origin ??
            runtime?.origin ??
            store.db.prepare("SELECT origin FROM config").get()?.origin,
          tlsMode: v["tls-mode"] ?? runtime?.tlsMode ?? "spki",
          hostLabel: v["host-label"] ?? runtime?.hostLabel,
          maxScopes:
            runtime?.maxScopes ??
            (v.scopes ? parseScopes(v.scopes) : maxScopes),
        }),
      );
    } else throw Error();
  } finally {
    store.db.close();
  }
}
main().catch((e) => {
  console.error(
    e instanceof StartupError
      ? e.message
      : "Bridge 启动失败，请检查参数、端口、证书 SAN 和专用数据目录，运行 orchbee-bridge doctor",
  );
  process.exitCode = 1;
});
