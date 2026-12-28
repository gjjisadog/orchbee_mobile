import { it, expect, vi, beforeEach, afterEach } from "vitest";
import { execFileSync } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { mkdtempSync, rmSync, statSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { WebSocket } from "ws";
import {
  PairingQrV1,
  SnapshotResponse,
  MAX_CLIENT_MSG_BYTES,
} from "@orchbee-mobile/protocol";
import { serve } from "../src/index.js";
import { bindHost } from "../src/http/bind.js";
import { Store } from "../src/http/store.js";
import { fingerprint, verifyHost } from "../src/http/tls.js";

import { connect, http, pair, type Bridge } from "./gateway-client.js";
import {
  mock,
  opened,
  event,
  snapshot,
  page,
  get,
  observe,
  frame,
  control,
  reply,
  closed,
  tid,
  place,
  type Child,
} from "./mock.js";

let b: Bridge, children: Child[], logs: string[];
beforeEach(async () => {
  logs = [];
  vi.spyOn(console, "log").mockImplementation((line) => logs.push(line));
  const m = mock((c) => {
    if (c.args.includes("events")) return c.send(opened);
    if (c.args.includes("observe")) {
      c.send(observe);
      c.send(frame);
      return;
    }
    if (c.args.includes("control")) {
      c.send(control);
      let ordinal = 0;
      c.stdin.on("data", (chunk) => {
        const r = JSON.parse(chunk.toString()),
          operation = r.type.slice(9);
        if (operation === "release") {
          c.send(closed);
          c.finish();
          return;
        }
        const outcome =
          operation === "resize"
            ? {
                kind: "resized",
                geometry: {
                  columns: r.cols,
                  rows: r.rows,
                  cellPixelHeight: 0,
                  cellPixelWidth: 0,
                },
              }
            : operation === "scroll"
              ? { kind: "scroll-accepted" }
              : {
                  kind: "input-accepted",
                  acceptedBytes: r.text ? Buffer.byteLength(r.text) : 1,
                };
        c.send({
          ...reply,
          result: { ordinal: String(++ordinal), operation, outcome },
        });
      });
      return;
    }
    if (c.args.includes("snapshot")) c.send(snapshot);
    else if (c.args.includes("list")) c.send(page);
    else if (c.args.includes("get")) c.send(get);
    else if (c.args.includes("create"))
      c.send({
        schema: "orchbee.workspace.creation",
        version: 1,
        result: {
          outcome: "completed",
          workspace: {
            schema: "orchbee.mutation.result",
            version: 1,
            result: {
              action: "workspace.create",
              outcome: "committed",
              workspaceId: place.workspaceId,
            },
          },
        },
      });
    else if (c.args.includes("close"))
      c.send({
        schema: "orchbee.mutation.result",
        version: 1,
        result: { action: "panel.close", outcome: "committed" },
      });
    c.finish();
  });
  children = m.children;
  b = await serve(m.runner, {
    port: 0,
    dataDir: mkdtempSync(join(tmpdir(), "bridge-")),
    maxScopes: ["read", "write", "manage"],
  });
});
afterEach(async () => {
  vi.restoreAllMocks();
  await b.stop();
  rmSync(b.store.dir, { recursive: true, force: true });
  expect(children.every((c) => c.done)).toBe(true);
});
it("restricts literal binds, verifies SAN, permissions and OpenSSL SPKI", async () => {
  for (const host of [
    "0.0.0.0",
    "::",
    "8.8.8.8",
    "100.128.0.1",
    "::ffff:10.1.1.1",
    "example.com",
  ])
    expect(() => bindHost(host, true)).toThrow();
  for (const host of [
    "127.0.0.1",
    "100.64.0.1",
    "100.127.255.255",
    "fd7a:115c:a1e0::1",
  ])
    expect(bindHost(host)).toBe(host);
  for (const host of ["10.1.2.3", "172.31.0.1", "192.168.0.2", "fc00::1"]) {
    expect(() => bindHost(host)).toThrow();
    expect(bindHost(host, true)).toBe(host);
  }
  expect(() => verifyHost(b.cert, "wrong.invalid")).toThrow();
  const pub = execFileSync("openssl", ["x509", "-pubkey", "-noout"], {
    input: b.cert,
  });
  const der = execFileSync("openssl", ["pkey", "-pubin", "-outform", "DER"], {
    input: pub,
  });
  expect(fingerprint(b.cert)).toBe(
    execFileSync("openssl", ["dgst", "-sha256", "-binary"], {
      input: der,
    }).toString("base64"),
  );
  for (const file of ["", "cert.pem", "key.pem", "bridge.sqlite"])
    expect(statSync(join(b.store.dir, file)).mode & 0o777).toBe(
      file ? 0o600 : 0o700,
    );
  expect((await http(b, "health")).json.data).toEqual({ v: 1, ready: true });
  await b.hub.shutdown();
  expect((await http(b, "health")).status).toBe(503);
});
it("redeems once across processes, caps scopes, expires and rate limits", async () => {
  const local = new Store(b.store.dir);
  const qr = PairingQrV1.parse(local.issue(b.cert, ["read", "takeover"]));
  local.db.close();
  const redeem = (code: string) =>
    http(b, "pair", { code, deviceName: "Private/Name" });
  const results = await Promise.all([redeem(qr.code), redeem(qr.code)]);
  expect(results.map((r) => r.status).sort()).toEqual([200, 401]);
  const { token, scopes } = results.find((r) => r.status === 200)!.json.data;
  expect(scopes).toEqual(["read"]);
  expect(readFileSync(join(b.store.dir, "bridge.sqlite")).includes(token)).toBe(
    false,
  );
  const expired = b.store.issue(b.cert);
  b.store.db.exec("UPDATE codes SET expires=0");
  for (let i = 0; i < 3; i++)
    expect((await redeem(expired.code)).status).toBe(401);
  expect((await redeem(expired.code)).status).toBe(429);
});
const sub = {
  type: "term.sub",
  sid: "s",
  terminalId: tid,
  cols: 120,
  rows: 40,
};
const acquire = { type: "term.acquire", sid: "s", takeover: false };
it("rejects unauthorized REST and upgrades, strict shapes and excessive bodies", async () => {
  const { token } = await pair(b, ["read"]);
  expect((await http(b, "snapshot")).status).toBe(401);
  expect((await http(b, "snapshot?token=" + token)).status).toBe(400);
  expect((await http(b, "workspaces", { label: "x" }, token)).status).toBe(403);
  expect(
    (await http(b, "pair", { code: "x".repeat(MAX_CLIENT_MSG_BYTES) })).status,
  ).toBe(413);
  expect(
    (await http(b, "pair", { ...b.store.issue(b.cert), deviceName: "X" }))
      .status,
  ).toBe(400);
  for (const [proto, headers, status] of [
    ["orchbee.v1", { Origin: "https://example.org" }, 403],
    ["unknown", {}, 426],
    ["orchbee.v1", {}, 401],
  ] as const) {
    const ws = new WebSocket(
      b.origin.replace("https", "wss") + "/v1/ws",
      proto,
      {
        ca: b.cert,
        headers: {
          ...headers,
          ...(status === 401 ? {} : { Authorization: "Bearer " + token }),
        },
      },
    );
    const [, res] = await once(ws, "unexpected-response");
    expect(res.statusCode).toBe(status);
    res.resume();
  }
  const a = await connect(b, token);
  await a.send(acquire, "FORBIDDEN");
  expect(children).toHaveLength(1);
});
it("serializes concurrent identical writes, rejects stale revisions, changed requests and orphan pending", async () => {
  const { token } = await pair(b, ["manage", "read"]);
  const { etag } = await http(b, "snapshot", undefined, token);
  expect(etag).toBe('"36"');
  const key = randomUUID();
  const write = (label = "Test", revision = etag!, k = key) =>
    http(b, "workspaces", { label }, token, {
      "If-Match": revision,
      "Idempotency-Key": k,
    });
  const [a, c] = await Promise.all([write(), write()]);
  expect(a.status).toBe(200);
  expect(c.json.data).toEqual(a.json.data);
  expect((await write("Other")).status).toBe(409);
  expect((await write("Test", '"35"', randomUUID())).status).toBe(409);
  expect((await write("Test", "36", randomUUID())).status).toBe(400);
  expect(children.filter((c) => c.args.includes("create"))).toHaveLength(1);
  b.store.db.exec("UPDATE writes SET result=NULL");

  expect((await write()).json.error.delivery).toBe("unknown");
});
it("binds preview to device, targets and TTL, consumes once", async () => {
  const { token } = await pair(b, ["manage"]);
  const post = (confirmId?: string) =>
    http(
      b,
      "panels/" + place.panelId + (confirmId ? "/close" : "/close-preview"),
      confirmId ? { confirmId } : {},
      token,
      { "If-Match": '"36"', "Idempotency-Key": randomUUID() },
    );
  const preview = async () => (await post()).json.data.confirmId;
  const first = await preview();
  expect((await post(first)).json.data.state).toBe("closed");
  expect((await post(first)).status).toBe(409);
  const second = await preview();
  const spy = vi
    .spyOn(b.client, "closePreview")
    .mockResolvedValueOnce({ revision: "36", targets: [] });
  expect((await post(second)).status).toBe(409);
  spy.mockRestore();
  const now = Date.now();
  vi.spyOn(Date, "now").mockReturnValue(now + 31000);
  expect((await post(second)).status).toBe(409);
  expect(children.filter((c) => c.args.includes("--confirm"))).toHaveLength(1);
});
it("streams events and four views, protects control, disconnects on revocation and redacts audit", async () => {
  const { token, deviceId } = await pair(b);
  const s = SnapshotResponse.parse(
    (await http(b, "snapshot", undefined, token)).json,
  ).data;
  const a = await connect(b, token);
  await a.send({ type: "events.sub", sessionId: s.sessionId, after: s.cursor });
  children[0]!.send(event);
  await a.wait("event");
  await Promise.all(["s", "2", "3", "4"].map((sid) => a.send({ ...sub, sid })));
  await a.wait("term.frame");
  await a.send({ ...sub, sid: "5" }, "CONFLICT");
  await a.send({ type: "term.unsub", sid: "2" });
  await a.send({ ...sub, sid: "2" }, "CONFLICT");
  const count = children.length;
  await a.send({ ...acquire, takeover: true }, "FORBIDDEN");
  expect(children).toHaveLength(count);
  const lease = await a.send(acquire);
  let n = 0;
  for (const msg of [
    { type: "term.input", text: "secret-input" },
    { type: "term.key", key: "enter" },
    { type: "term.resize", cols: 80, rows: 24 },
    { type: "term.scroll", direction: "up", lines: 1 },
  ])
    await a.send({ ...msg, sid: "s", lease, n: String(++n) });
  const off = once(a.ws, "close");
  const local = new Store(b.store.dir);
  local.revoke(deviceId);
  local.db.close();
  expect((await http(b, "snapshot", undefined, token)).status).toBe(401);
  expect((await off)[0]).toBe(1008);
  await vi.waitFor(() => expect(b.mux.hasActiveLease(tid)).toBe(false));
  for (const line of logs)
    expect(Object.keys(JSON.parse(line))).toEqual([
      "ts",
      "deviceId",
      "action",
      "status",
      "code",
      "durationMs",
    ]);
  for (const secret of [
    token,
    "secret-input",
    frame.result.bytes,
    "/private/path",
    lease!,
    tid,
  ])
    expect(logs.join("")).not.toContain(secret);
});
it("disconnects after 30 seconds without pong and releases the lease", async () => {
  const { token } = await pair(b);
  const a = await connect(b, token, false);
  await a.send(sub);
  await a.send(acquire);
  expect(b.mux.hasActiveLease(tid)).toBe(true);
  await once(a.ws, "close");
  await vi.waitFor(() => expect(b.mux.hasActiveLease(tid)).toBe(false));
}, 36000);
it("checks Agent placement, approval state and body schemas before mutations", async () => {
  const { token, deviceId } = await pair(b, ["read", "write", "manage"]);
  const getPath = "agents/" + tid;
  expect(
    (await http(b, "agents", undefined, token)).json.data.agents,
  ).toHaveLength(1);
  expect((await http(b, getPath, undefined, token)).json.data).toMatchObject({
    terminalId: tid,
    status: "blocked",
  });
  const read = vi
    .spyOn(b.client, "readAgent")
    .mockResolvedValue({ text: "example", truncated: false });
  expect(
    (await http(b, getPath + "/read?lines=500", undefined, token)).status,
  ).toBe(200);
  expect(read).toHaveBeenCalledWith(tid, 500);
  expect(
    (await http(b, getPath + "/read?lines=501", undefined, token)).status,
  ).toBe(400);
  const post = (path: string, body: unknown) =>
    http(b, path, body, token, {
      "If-Match": '"36"',
      "Idempotency-Key": randomUUID(),
    });
  const send = vi
    .spyOn(b.client, "sendAgent")
    .mockResolvedValue({ state: "working", inputStatus: "accepted" });
  expect((await post(getPath + "/send", { text: "private" })).status).toBe(200);
  expect(
    (await post(getPath + "/send", { text: "private", exec: "bad" })).status,
  ).toBe(400);
  expect(send).toHaveBeenCalledTimes(1);
  const keys = vi.spyOn(b.client, "sendAgentKeys").mockResolvedValue({
    inputStatus: "accepted",
    recordsAccepted: 1,
    cleanupStatus: "confirmed",
  });
  const approval = {
    keys: ["enter"],
    expectedStatus: "blocked",
    expectedSequence: "9007199254740993",
  };
  expect(
    (await post(getPath + "/send-keys", { ...approval, expectedSequence: "1" }))
      .status,
  ).toBe(409);
  expect((await post(getPath + "/send-keys", approval)).status).toBe(200);
  expect(keys).toHaveBeenCalledTimes(1);
  expect(
    (await post("agents/start", { program: "unknown", panelId: place.panelId }))
      .status,
  ).toBe(403);
  expect((await post("tabs", { workspaceId: tid, label: "Test" })).status).toBe(
    404,
  );
  expect(
    (await post("panels", { panelId: tid, direction: "left" })).status,
  ).toBe(404);
  expect(
    (await http(b, "devices/" + randomUUID(), undefined, token, {}, "DELETE"))
      .status,
  ).toBe(403);
  expect(
    (await http(b, "devices/" + deviceId, undefined, token, {}, "DELETE"))
      .status,
  ).toBe(200);
  expect((await http(b, "snapshot", undefined, token)).status).toBe(401);
});
it("rechecks the revision after an overlapping mutation, including distinct keys", async () => {
  const { token } = await pair(b, ["manage"]);
  const state = await b.hub.getConsistentSnapshot();
  vi.spyOn(b.hub, "getConsistentSnapshot").mockImplementation(async () => ({
    ...state,
  }));
  const write = vi
    .spyOn(b.client, "createWorkspace")
    .mockImplementation(async () => {
      state.revision = "37";
      return { workspaceId: place.workspaceId };
    });
  const post = () =>
    http(b, "workspaces", { label: "A" }, token, {
      "If-Match": '"36"',
      "Idempotency-Key": randomUUID(),
    });
  expect(
    (await Promise.all([post(), post()])).map((r) => r.status).sort(),
  ).toEqual([200, 409]);
  expect(write).toHaveBeenCalledTimes(1);
});
it("enforces WSS max payload and drops a stalled send after five seconds", async () => {
  const { token } = await pair(b);
  const a = await connect(b, token);
  const tooLarge = once(a.ws, "close");
  a.ws.send("x".repeat(MAX_CLIENT_MSG_BYTES + 1));
  expect((await tooLarge)[0]).toBe(1009);
  const other = await connect(b, token);
  const stalled = once(other.ws, "close");
  const send = WebSocket.prototype.send;
  vi.spyOn(WebSocket.prototype, "send").mockImplementation(function (
    this: WebSocket,
    ...args: Parameters<typeof send>
  ) {
    if (this === other.ws) send.apply(this, args);
  });
  other.ws.send(JSON.stringify({ ...sub, rid: "first" }));
  expect((await stalled)[0]).toBe(1013);
}, 9000);
