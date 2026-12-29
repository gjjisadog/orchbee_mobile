import { explorer } from "../fs/explorer.js";
import { workspaceRoot } from "../fs/sandbox.js";
import { randomUUID } from "node:crypto";
import type { IncomingMessage, ServerResponse } from "node:http";
import * as p from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { id, input } from "../cli/results.js";
import type { Gateway } from "./server.js";
import { audit, failure } from "./audit.js";
import type { Device } from "./store.js";

function bad(): never {
  throw new BridgeError("BAD_REQUEST");
}
export function terminal(snapshot: p.SnapshotV1, target: string) {
  input(id, target);
  function has(node: p.NodeV1): boolean {
    return node.kind === "panel"
      ? node.terminals.some((t) => t.terminalId === target)
      : node.children.some(has);
  }
  if (!snapshot.workspaces.some((w) => w.tabs.some((t) => has(t.root))))
    throw new BridgeError("NOT_FOUND");
}
async function body(req: IncomingMessage) {
  const chunks: Buffer[] = [];
  let bytes = 0;
  if (Number(req.headers["content-length"]) > p.MAX_CLIENT_MSG_BYTES)
    throw new BridgeError("PAYLOAD_TOO_LARGE");
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    bytes += chunk.length;
    if (bytes > p.MAX_CLIENT_MSG_BYTES)
      throw new BridgeError("PAYLOAD_TOO_LARGE");
    chunks.push(chunk);
  }
  try {
    return JSON.parse(
      new TextDecoder("utf8", { fatal: true }).decode(Buffer.concat(chunks)),
    );
  } catch {
    bad();
  }
}
export async function rest(
  g: Gateway,
  req: IncomingMessage,
  res: ServerResponse,
) {
  const { auth, hub, mux, client, writes } = g,
    start = Date.now(),
    requestId = randomUUID();
  let device: Device | undefined,
    action = "http";
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.setHeader("Cache-Control", "no-store");
  async function route() {
    const [path, query] = req.url!.split(/\?(.*)/s),
      method = req.method;
    if (!path?.startsWith("/v1/")) bad();
    const read =
      method === "GET" && /^\/v1\/agents\/([a-f0-9]{32})\/read$/.exec(path);
    const workspace =
      method === "GET" &&
      /^\/v1\/workspaces\/([^/]+)\/(files|file|search|git\/status|git\/diff)$/.exec(
        path,
      );
    if (
      !workspace &&
      query !== undefined &&
      (!read || !/^lines=[1-9]\d{0,2}$/.test(query))
    )
      bad();
    if (
      method !== "POST" &&
      (req.headers["transfer-encoding"] ||
        Number(req.headers["content-length"] ?? 0) !== 0)
    )
      bad();
    if (method === "GET" && path === "/v1/health") {
      action = "health";
      if (!hub.ready) res.statusCode = 503;
      return { v: 1, ready: hub.ready };
    }
    if (method === "POST" && path === "/v1/pair") {
      action = "pair";
      const max = auth.pair(req.socket.remoteAddress!);
      return auth.store.exchange(input(p.PairRequest, await body(req)), max);
    }
    const d = (device = auth.device(req));
    if (method === "DELETE" && /^\/v1\/devices\/[^/]+$/.test(path)) {
      action = "revoke";
      if (path !== "/v1/devices/" + d.deviceId)
        throw new BridgeError("FORBIDDEN");
      auth.store.revoke(d.deviceId);
      g.kick(d.deviceId);
      return { revoked: true };
    }
    if (method === "GET") {
      auth.check(d, "read");
      if (workspace) {
        const workspaceId = workspace[1]!,
          operation = workspace[2]!;
        action = "workspace." + operation;
        const snapshot = await client.getSnapshot();
        if (snapshot.sessionId !== hub.sessionId)
          throw new BridgeError("UPSTREAM_UNAVAILABLE");
        auth.check(d, "read");
        return explorer(
          workspaceRoot(snapshot, workspaceId),
          workspaceId,
          operation,
          query,
        );
      }
      if (path === "/v1/snapshot") {
        action = "snapshot";
        const s = await hub.getConsistentSnapshot();
        res.setHeader("ETag", '"' + s.revision + '"');
        return s;
      }
      if (path === "/v1/agents") {
        action = "agents";
        return { agents: (await hub.getConsistentSnapshot()).agents };
      }
      const target = read
        ? read[1]
        : /^\/v1\/agents\/([a-f0-9]{32})$/.exec(path)?.[1];
      if (target) {
        action = read ? "agent.read" : "agent.get";
        const { lines } = input(
          p.ReadAgentRequest,
          query ? { lines: query.slice(6) } : {},
        );
        terminal(await hub.getConsistentSnapshot(), target);
        return read ? client.readAgent(target, lines) : client.getAgent(target);
      }
    }
    if (method !== "POST") throw new BridgeError("NOT_FOUND");
    const send = /^\/v1\/agents\/([a-f0-9]{32})\/(send|send-keys)$/.exec(path);
    const close =
      /^\/v1\/(workspaces|tabs|panels)\/([a-f0-9]{32})\/(close-preview|close)$/.exec(
        path,
      );
    const scope = send ? "write" : "manage";
    auth.check(d, scope);
    const headers = input(p.WriteHeaders, {
      "if-match": req.headers["if-match"],
      "idempotency-key": req.headers["idempotency-key"],
    });
    const data = await body(req);
    auth.check(d, scope);
    action = send?.[2] ?? close?.[3] ?? "create";
    return writes.run(
      d.deviceId,
      headers["idempotency-key"],
      [path, headers["if-match"], data],
      async () => {
        if (res.destroyed) throw new BridgeError("UPSTREAM_UNAVAILABLE");
        auth.check(d, scope);
        const s = await hub.getConsistentSnapshot();
        const check = () => {
          auth.check(d, scope);
          if (hub.sessionId !== s.sessionId)
            throw new BridgeError("UPSTREAM_UNAVAILABLE");
          if (headers["if-match"] !== '"' + s.revision + '"')
            throw new BridgeError("CONFLICT");
        };
        check();
        function resource(collection: string, target: string) {
          input(id, target);
          function has(n: p.NodeV1): boolean {
            return n.kind === "panel"
              ? n.panelId === target
              : n.children.some(has);
          }
          if (
            !s.workspaces.some((w) =>
              collection === "workspaces"
                ? w.workspaceId === target
                : w.tabs.some((t) =>
                    collection === "tabs" ? t.tabId === target : has(t.root),
                  ),
            )
          )
            throw new BridgeError("NOT_FOUND");
        }
        if (send) {
          const target = send[1]!;
          terminal(s, target);
          return send[2] === "send"
            ? mux.guardedAgentSend(
                target,
                input(p.SendAgentRequest, data).text,
                check,
              )
            : mux.guardedAgentSendKeys(
                target,
                input(p.SendKeysRequest, data),
                check,
              );
        }
        if (close) {
          const params = input(p.CloseParams, {
            collection: close[1],
            id: close[2],
          });
          resource(params.collection, params.id);
          const confirm =
            close[3] === "close"
              ? input(p.CloseRequest, data).confirmId
              : undefined;
          if (!confirm) input(p.ClosePreviewRequest, data);
          const preview = await client.closePreview(params);
          check();
          if (preview.revision !== s.revision)
            throw new BridgeError("CONFLICT");
          const confirmId = writes.confirm(
            [d.deviceId, s.sessionId, params, preview],
            confirm,
          );
          return confirm
            ? client.closeResource(params)
            : { ...preview, confirmId };
        }
        switch (path) {
          case "/v1/workspaces":
            return client.createWorkspace(
              input(p.CreateWorkspaceRequest, data),
            );
          case "/v1/tabs": {
            const r = input(p.CreateTabRequest, data);
            resource("workspaces", r.workspaceId);
            return client.createTab(r);
          }
          case "/v1/panels": {
            const r = input(p.CreatePanelRequest, data);
            resource("panels", r.panelId);
            return client.splitPanel(r);
          }
          case "/v1/agents/start": {
            const r = input(p.StartAgentRequest, data);
            resource("panels", r.panelId);
            return client.startAgent(r);
          }
          default:
            throw new BridgeError("NOT_FOUND");
        }
      },
    );
  }
  try {
    const data = await route();
    if (
      data &&
      typeof data === "object" &&
      "state" in data &&
      data.state === "pending"
    )
      res.statusCode = 202;
    res.end(JSON.stringify({ requestId, data }));
    audit(device?.deviceId, action, res.statusCode, start);
  } catch (e) {
    const { status, code, retryable, delivery } = failure(e);
    if (!req.complete) {
      res.setHeader("Connection", "close");
      req.resume();
    }
    res.statusCode = status;
    res.end(
      JSON.stringify({
        requestId,
        error: { code, message: code, retryable, delivery },
      }),
    );
    audit(device?.deviceId, action, status, start, code);
  }
}
