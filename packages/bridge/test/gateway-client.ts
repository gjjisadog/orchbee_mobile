import { request } from "node:https";
import { randomUUID } from "node:crypto";
import { WebSocket } from "ws";
import { expect, vi } from "vitest";
import {
  PushV1,
  PairResponse,
  type DeviceScope,
} from "@orchbee-mobile/protocol";
import type { serve } from "../src/index.js";

export type Bridge = Awaited<ReturnType<typeof serve>>;
export function http(
  b: Bridge,
  path: string,
  body?: unknown,
  token?: string,
  headers: Record<string, string> = {},
  method = body === undefined ? "GET" : "POST",
) {
  return new Promise<{ status: number; json: any; etag: string | undefined }>(
    (resolve, reject) => {
      const req = request(
        b.origin + "/v1/" + path,
        {
          ca: b.cert,
          method,
          agent: false,
          headers: {
            ...(token ? { Authorization: "Bearer " + token } : {}),
            ...headers,
          },
        },
        (res) => {
          let text = "";
          res.on("data", (chunk) => (text += chunk));
          res.on("end", () =>
            resolve({
              status: res.statusCode!,
              json: JSON.parse(text),
              etag: res.headers.etag,
            }),
          );
        },
      );
      req.on("error", reject);
      req.end(JSON.stringify(body));
    },
  );
}
export async function pair(
  b: Bridge,
  scopes: DeviceScope[] = ["read", "write"],
) {
  const { code } = b.store.issue(b.cert, scopes);
  const res = await http(b, "pair", { code, deviceName: "Test" });
  return PairResponse.parse(res.json).data;
}
export async function connect(b: Bridge, token: string, autoPong = true) {
  const ws = new WebSocket(
    b.origin.replace("https", "wss") + "/v1/ws",
    "orchbee.v1",
    { ca: b.cert, autoPong, headers: { Authorization: "Bearer " + token } },
  );
  const messages: PushV1[] = [];
  ws.on("message", (raw) =>
    messages.push(PushV1.parse(JSON.parse(raw.toString()))),
  );
  async function wait<T extends PushV1["type"]>(
    type: T,
    match: (m: Extract<PushV1, { type: T }>) => boolean = () => true,
  ) {
    return vi.waitFor(
      () => {
        const i = messages.findIndex(
          (m) => m.type === type && match(m as Extract<PushV1, { type: T }>),
        );
        if (i < 0) throw Error("Missing " + type);
        return messages.splice(i, 1)[0] as Extract<PushV1, { type: T }>;
      },
      { timeout: 6000, interval: 10 },
    );
  }
  const hello = await wait("hello");
  expect(hello.heartbeatMs).toBe(15000);
  async function send(msg: object, error?: string) {
    const rid = randomUUID();
    ws.send(JSON.stringify({ rid, ...msg }));
    const result = await vi.waitFor(
      () => {
        const m = messages.find((m) => "rid" in m && m.rid === rid);
        if (!m || !("rid" in m)) throw Error("Missing reply");
        return m;
      },
      { timeout: 6000, interval: 10 },
    );
    if (error) {
      expect(result).toMatchObject({ type: "error", code: error });
      return;
    }
    if (result.type === "error") throw Error(result.code);
    return result.lease;
  }
  return { ws, send, wait, hello, messages };
}
