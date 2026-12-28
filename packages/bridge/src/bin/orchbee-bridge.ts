#!/usr/bin/env node
import { parseArgs } from "node:util";
import { execFileSync } from "node:child_process";
import qr from "qrcode-terminal";
import { DeviceScope, StartAgentRequest } from "@orchbee-mobile/protocol";
import { Runner } from "../cli/runner.js";
import { serve } from "../http/server.js";
import { Store } from "../http/store.js";
import { loadTls, fingerprint } from "../http/tls.js";

async function main() {
  const str = { type: "string" } as const;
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
      "allow-lan": { type: "boolean" },
      "max-scopes": str,
      "allowed-programs": str,
      origin: str,
      scopes: str,
    },
  });
  if (extra.length) throw Error();
  const scopes = (s = "read") => DeviceScope.array().parse(s.split(","));
  const dataDir = v["data-dir"];
  if (command === "serve" && !sub) {
    const bin =
      v["orchbee-bin"] ??
      execFileSync("/usr/bin/which", ["orchbee"], {
        encoding: "utf8",
        stdio: "pipe",
      }).trim();
    const port = Number(v.port ?? 9443);
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw Error();
    const bridge = await serve(new Runner(bin, v.session ?? "default"), {
      ...(dataDir ? { dataDir } : {}),
      host: v.host ?? "127.0.0.1",
      port,
      allowLan: v["allow-lan"] ?? false,
      maxScopes: scopes(v["max-scopes"]),
      ...(v["allowed-programs"]
        ? {
            allowedPrograms: StartAgentRequest.shape.program
              .array()
              .parse(v["allowed-programs"].split(",")),
          }
        : {}),
    });
    let stopping = false;
    const stop = () => {
      if (!stopping) {
        stopping = true;
        void bridge.stop();
      }
    };
    process.once("SIGINT", stop);
    process.once("SIGTERM", stop);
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
      const payload = store.issue(
        loadTls(store.dir).cert,
        scopes(v.scopes),
        v.origin,
      );
      const json = JSON.stringify(payload);
      qr.generate(json, { small: true });
      console.log(json);
      console.log("sha256/" + payload.spkiSha256);
    } else throw Error();
  } finally {
    store.db.close();
  }
}
main().catch(() => {
  console.error(
    "Bridge command failed. Check options, certificate and data directory.",
  );
  process.exitCode = 1;
});
