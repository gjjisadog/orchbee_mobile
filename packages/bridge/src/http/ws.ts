import type { Server } from "node:https";
import { randomUUID } from "node:crypto";
import { WebSocketServer, WebSocket } from "ws";
import * as p from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { input } from "../cli/results.js";
import type { View } from "../session/terminal-mux.js";
import type { Gateway } from "./server.js";
import type { Device } from "./store.js";
import { terminal } from "./rest.js";
import { audit, failure } from "./audit.js";

export function sender(ws: WebSocket, close: (code: number) => void) {
  type Item = {
    text: string;
    size: number;
    sid?: string | undefined;
    frame?: string | undefined;
    priority: boolean;
  };
  const queue: Item[] = [];
  let bytes = 0,
    busy = false,
    timer: NodeJS.Timeout | undefined;
  function drain() {
    if (busy || !queue.length || ws.readyState !== WebSocket.OPEN) return;
    const item = queue.shift()!;
    busy = true;
    timer = setTimeout(() => close(1013), 5000);
    ws.send(item.text, (err) => {
      clearTimeout(timer);
      busy = false;
      bytes -= item.size;
      if (err) close(1013);
      else drain();
    });
  }
  ws.once("close", () => clearTimeout(timer));
  return (m: p.PushV1, sid = "sid" in m ? m.sid : undefined) => {
    if (ws.readyState !== WebSocket.OPEN) return;
    const text = JSON.stringify(m),
      size = Buffer.byteLength(text);
    if (size > p.MAX_UPSTREAM_LINE_BYTES) return close(1009);
    const priority = m.type === "ack" || m.type === "error";
    const frame =
      m.type === "term.frame"
        ? m.streamId + ":" + m.screen.generation
        : undefined;
    const item = { text, size, sid, frame, priority };
    let index = queue.length;
    if (priority) {
      while (
        index &&
        !queue[index - 1]!.priority &&
        queue[index - 1]!.sid !== sid
      )
        index--;
    } else if (frame) {
      for (let i = index - 1; i >= 0; i--) {
        const old = queue[i]!;
        if (old.sid !== sid) continue;
        if (old.frame === frame) {
          queue.splice(i, 1);
          bytes -= old.size;
          index--;
        }
        break;
      }
    }
    if (bytes + size > p.MAX_CONN_QUEUE_BYTES) return close(1013);
    bytes += size;
    queue.splice(index, 0, item);
    drain();
  };
}
export function websockets(server: Server, g: Gateway) {
  const wss = new WebSocketServer({
    noServer: true,
    perMessageDeflate: false,
    maxPayload: p.MAX_CLIENT_MSG_BYTES,
  });
  const peers = new Map<
    string,
    { deviceId: string; close: (code: number) => Promise<void> }
  >();
  const cleaning = new Set<Promise<void>>();
  const { auth, hub, mux } = g;
  const poll = setInterval(() => {
    for (const peer of peers.values()) {
      try {
        if (auth.store.active(peer.deviceId)) continue;
      } catch {}
      void peer.close(1008);
    }
  }, 250);
  server.on("upgrade", (req, socket, head) => {
    const start = Date.now();
    socket.on("error", () => socket.destroy());
    function reject(status: number) {
      audit(undefined, "upgrade", status, start);
      socket.end(
        "HTTP/1.1 " +
          status +
          " Rejected\r\nConnection: close\r\nContent-Length: 0\r\n\r\n",
      );
    }
    if (req.headers.origin !== undefined || req.url !== "/v1/ws")
      return reject(403);
    if (
      req.headers["sec-websocket-protocol"] !== "orchbee.v1" ||
      req.headers["sec-websocket-version"] !== "13"
    )
      return reject(426);
    try {
      const d = auth.device(req);
      auth.check(d, "read");
      const sessionId = hub.sessionId;
      if (!sessionId) return reject(503);
      wss.handleUpgrade(req, socket, head, (ws) => {
        audit(d.deviceId, "upgrade", 101, start);
        connect(ws, d, sessionId);
      });
    } catch (e) {
      reject(failure(e).status);
    }
  });
  function connect(ws: WebSocket, d: Device, sessionId: string) {
    const connectionId = randomUUID(),
      { deviceId } = d;
    const views = new Map<string, View>(),
      used = new Set<string>(),
      changing = new Set<string>(),
      rids = new Set<string>();
    let unsub: (() => void) | undefined, cleanup: Promise<void> | undefined;
    function close(code: number) {
      if (cleanup) return cleanup;
      clearInterval(ping);
      clearTimeout(timeout);
      unsub?.();
      peers.delete(connectionId);
      cleanup = mux.disconnect(connectionId);
      cleaning.add(cleanup);
      void cleanup.finally(() => cleaning.delete(cleanup!));
      if (ws.readyState === WebSocket.OPEN) ws.close(code);
      if (ws.readyState !== WebSocket.CLOSED)
        setTimeout(() => ws.terminate(), 1000).unref();
      return cleanup;
    }
    const push = sender(ws, close);
    peers.set(connectionId, { deviceId, close });
    const ping = setInterval(() => {
      if (ws.readyState === WebSocket.OPEN) ws.ping();
    }, p.HEARTBEAT_MS);
    const timeout = setTimeout(() => void close(1001), p.HEARTBEAT_TIMEOUT_MS);
    ws.on("pong", () => {
      if (!cleanup) {
        timeout.refresh();
        mux.heartbeat(connectionId);
      }
    });
    ws.on("close", () => void close(1000));
    ws.on("error", () => void close(1008));
    push({
      type: "hello",
      v: 1,
      connectionId,
      sessionId,
      heartbeatMs: p.HEARTBEAT_MS,
      maxStreams: p.MAX_STREAMS_PER_CONN,
    });
    ws.on("message", async (buf, binary) => {
      if (cleanup) return;
      const start = Date.now();
      let rid: string | undefined,
        sid: string | undefined,
        action = "message",
        answered = false;
      function ack(lease?: string, acceptedBytes?: number) {
        if (answered) return;
        answered = true;
        push({ type: "ack", rid: rid!, sid, lease, acceptedBytes });
        audit(deviceId, action, 200, start);
      }
      try {
        if (binary) return void close(1008);
        const raw = JSON.parse(buf.toString());
        rid = input(p.Id, raw?.rid);
        const r = input(p.RequestV1, raw);
        action = r.type;
        if (rids.has(rid)) throw new BridgeError("CONFLICT");
        if (rids.size >= 65536 || rid.length > 256) return void close(1008);
        rids.add(rid);
        auth.check(d, "read");
        if (hub.sessionId !== sessionId)
          throw new BridgeError("UPSTREAM_UNAVAILABLE");
        if (r.type === "events.sub") {
          if (unsub || r.sessionId !== sessionId)
            throw new BridgeError("CONFLICT");
          ack();
          let gap = false;
          const off = hub.subscribe(
            r.after,
            (m) => push(m),
            (m) => {
              gap = true;
              unsub = undefined;
              push(m);
            },
          );
          if (!gap && !cleanup) unsub = off;
          else off();
          return;
        }
        if (r.type === "events.unsub") {
          unsub?.();
          unsub = undefined;
          return ack();
        }
        sid = r.sid;
        if (sid.length > 256) throw new BridgeError("BAD_REQUEST");
        if (r.type !== "term.sub" && r.type !== "term.unsub")
          auth.check(d, "write");
        if (r.type === "term.acquire" && r.takeover) auth.check(d, "takeover");
        if (changing.has(sid)) throw new BridgeError("BUSY");
        if ("lease" in r)
          return ack(undefined, await mux.write(connectionId, r));
        changing.add(sid);
        try {
          if (r.type === "term.sub") {
            if (used.has(sid) || views.size >= p.MAX_STREAMS_PER_CONN)
              throw new BridgeError("CONFLICT");
            used.add(sid);
            const v = {
              connectionId,
              deviceId,
              sid,
              terminalId: r.terminalId,
              cols: r.cols,
              rows: r.rows,
            };
            views.set(sid, v);
            try {
              const snapshot = await hub.getConsistentSnapshot();
              if (snapshot.sessionId !== sessionId)
                throw new BridgeError("CONFLICT");
              terminal(snapshot, r.terminalId);
              if (cleanup) return;
              auth.check(d, "read");
              await mux.observe(
                v,
                (m) => {
                  if (m.type === "term.frame") {
                    v.cols = m.screen.sourceWidth;
                    v.rows = m.screen.sourceHeight;
                  }
                  push(m);
                  if (m.type === "term.closed") {
                    views.delete(v.sid);
                    void mux.unsubscribe(connectionId, v.sid).catch(() => {});
                  }
                },
                () => ack(),
              );
            } catch (e) {
              views.delete(sid);
              throw e;
            }
          } else {
            const v = views.get(sid);
            if (!v) throw new BridgeError("NOT_FOUND");
            if (r.type === "term.unsub") {
              views.delete(sid);
              await mux.unsubscribe(connectionId, sid);
              ack();
            } else if (r.type === "term.acquire")
              await mux.acquire(
                { ...v, takeover: r.takeover },
                undefined,
                (token) => ack(token),
              );
            else await mux.release(connectionId, sid, () => ack());
          }
        } finally {
          changing.delete(sid);
        }
      } catch (e) {
        const { code, delivery, status, acceptedBytes } = failure(e);
        if (!rid || code === "UNAUTHORIZED") return void close(1008);
        if (!answered) {
          push({ type: "error", rid, code, delivery, acceptedBytes }, sid);
          audit(deviceId, action, status, start, code);
        }
      }
    });
  }
  return {
    kick(id: string) {
      for (const peer of peers.values())
        if (peer.deviceId === id) void peer.close(1008);
    },
    async stop() {
      clearInterval(poll);
      for (const peer of peers.values()) void peer.close(1001);
      wss.close();
      await Promise.all(cleaning);
    },
  };
}
