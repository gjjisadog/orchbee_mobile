import { createServer } from "node:https";
import { createServer as createHttpServer } from "node:http";
import { Runtime, writeRuntime } from "./runtime.js";
import { once } from "node:events";
import type { DeviceScope, TlsMode } from "@orchbee-mobile/protocol";
import { OrchbeeClient } from "../cli/orchbee-client.js";
import type { Runner } from "../cli/runner.js";
import { EventHub } from "../session/event-hub.js";
import { TerminalMux } from "../session/terminal-mux.js";
import { Auth } from "./auth.js";
import { Store } from "./store.js";
import { Writes } from "./idempotency.js";
import { bindHost } from "./bind.js";
import { loadTls, verifyHost } from "./tls.js";
import { rest } from "./rest.js";
import { websockets } from "./ws.js";

export type Gateway = {
  client: OrchbeeClient;
  auth: Auth;
  writes: Writes;
  hub: EventHub;
  mux: TerminalMux;
  kick: (id: string) => void;
};
export async function serve(
  runner: Runner,
  options: {
    dataDir?: string;
    deferRuntime?: boolean;
    publicOrigin?: string;
    tlsMode?: TlsMode;
    hostLabel?: string;
    localHttpProxy?: boolean;
    host?: string;
    port?: number;
    allowLan?: boolean;
    maxScopes?: DeviceScope[];
    allowedPrograms?: string[];
  } = {},
) {
  const host = bindHost(options.host, options.allowLan);
  const tlsMode = options.tlsMode ?? (options.localHttpProxy ? "ca" : "spki");
  if (
    options.localHttpProxy &&
    (host !== "127.0.0.1" || !options.publicOrigin || tlsMode !== "ca")
  )
    throw Error("HTTP proxy requires IPv4 loopback and a public HTTPS origin");
  const store = new Store(options.dataDir);
  let tls;
  try {
    tls = options.localHttpProxy ? undefined : loadTls(store.dir, host);
  } catch (e) {
    store.db.close();
    throw e;
  }
  const client = new OrchbeeClient(
    runner,
    options.allowedPrograms ?? ["codex", "claude", "agy", "gemini", "opencode"],
  );
  const hub = new EventHub(client),
    mux = new TerminalMux(client);
  const g: Gateway = {
    client,
    hub,
    mux,
    auth: new Auth(store, options.maxScopes),
    writes: new Writes(store.db),
    kick: (id) => ws.kick(id),
  };
  const server = tls
    ? createServer({ ...tls, minVersion: "TLSv1.2" })
    : createHttpServer();
  server.on("request", (req, res) => void rest(g, req, res));
  const ws = websockets(server, g);
  async function stop() {
    const stopped = new Promise<void>((resolve) =>
      server.close(() => resolve()),
    );
    server.closeAllConnections();
    await Promise.all([ws.stop(), hub.shutdown()]);
    await mux.shutdown();
    await runner.shutdown();
    await stopped;
    store.db.close();
  }
  try {
    server.listen(options.port ?? 9443, host);
    await once(server, "listening");
    const address = server.address();
    if (!address || typeof address === "string") throw Error();
    const origin =
      options.publicOrigin ??
      "https://" +
        (host.includes(":") ? "[" + host + "]" : host) +
        ":" +
        address.port;
    const runtime = Runtime.parse({
      origin,
      tlsMode,
      hostLabel: options.hostLabel,
      maxScopes: options.maxScopes ?? ["read"],
    });
    if (tls && tlsMode === "spki")
      verifyHost(tls.cert, new URL(origin).hostname.replace(/^\[|\]$/g, ""));
    function publishRuntime() {
      store.setOrigin(origin);
      writeRuntime(store.dir, runtime);
    }
    if (!options.deferRuntime) publishRuntime();
    await hub.start().catch(() => {});
    return {
      ...g,
      origin,
      store,
      runtime,
      publishRuntime,
      localPort: address.port,
      cert: tls?.cert ?? Buffer.alloc(0),
      stop,
    };
  } catch (e) {
    await stop();
    throw e;
  }
}
