import { createServer } from "node:https";
import { once } from "node:events";
import type { DeviceScope } from "@orchbee-mobile/protocol";
import { OrchbeeClient } from "../cli/orchbee-client.js";
import type { Runner } from "../cli/runner.js";
import { EventHub } from "../session/event-hub.js";
import { TerminalMux } from "../session/terminal-mux.js";
import { Auth } from "./auth.js";
import { Store } from "./store.js";
import { Writes } from "./idempotency.js";
import { bindHost } from "./bind.js";
import { loadTls } from "./tls.js";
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
    host?: string;
    port?: number;
    allowLan?: boolean;
    maxScopes?: DeviceScope[];
    allowedPrograms?: string[];
  } = {},
) {
  const host = bindHost(options.host, options.allowLan),
    store = new Store(options.dataDir);
  const tls = loadTls(store.dir, host);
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
  const server = createServer(
    { ...tls, minVersion: "TLSv1.2" },
    (req, res) => void rest(g, req, res),
  );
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
      "https://" +
      (host.includes(":") ? "[" + host + "]" : host) +
      ":" +
      address.port;
    store.setOrigin(origin);
    await hub.start().catch(() => {});
    return { ...g, origin, store, cert: tls.cert, stop };
  } catch (e) {
    await stop();
    throw e;
  }
}
