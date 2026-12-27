import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import type { ZodType } from "zod";
import * as p from "../src/index.js";

const read = (name: string) =>
  readFileSync(
    new URL("../fixtures/" + name + ".v1.json", import.meta.url),
    "utf8",
  );
const snapshot = JSON.parse(read("snapshot"));
const qr = JSON.parse(read("pairing-qr"));
it("preserves recursive splits, ordered bindings and file panels", () => {
  const result = p.SnapshotV1.parse(snapshot);
  expect(result).toEqual(snapshot);
  expect(result.cursor.sequence).toBe("9007199254740993");
  const root = result.workspaces[0]!.tabs[0]!.root;
  expect(root).toMatchObject({
    kind: "split",
    children: [
      {
        kind: "panel",
        terminals: [
          { terminalId: result.agents[0]!.terminalId },
          { terminalId: result.agents[1]!.terminalId },
        ],
      },
      { kind: "split", children: [{ kind: "panel" }, { terminals: [] }] },
    ],
  });
  expect(p.NodeV1.safeParse({ ...root, children: [root] }).success).toBe(false);
});
it("compares uint64 without rounding or lexical ordering", () => {
  expect(p.parseUint64("18446744073709551615")).toBe(2n ** 64n - 1n);
  expect(p.parseUint64("0")).toBe(0n);
  expect(p.compareDec("9", "10")).toBe(-1);
  expect(p.compareDec("10", "10")).toBe(0);
  expect(p.isStrictlyAfter("9007199254740993", "9007199254740992")).toBe(true);
  const { cursor } = snapshot;
  expect(
    p.compareCursorSameEpoch(cursor, {
      ...cursor,
      sequence: "9007199254740992",
    }),
  ).toBe(1);
  expect(() =>
    p.compareCursorSameEpoch(cursor, { ...cursor, epoch: "other" }),
  ).toThrow(RangeError);
});
it.each([
  "",
  "01",
  "00",
  "1.0",
  "-1",
  "+1",
  "1\n",
  " 1",
  "1e2",
  "18446744073709551616",
  1,
])("rejects invalid decimal %j", (value) =>
  expect(() => p.Dec.parse(value)).toThrow(),
);
it("pins all key encodings", () => {
  expect(p.KEY_BASE64).toEqual({
    esc: "Gw==",
    tab: "CQ==",
    enter: "DQ==",
    up: "G1tB",
    down: "G1tC",
    left: "G1tE",
    right: "G1tD",
    "ctrl+c": "Aw==",
  });
  for (const key of p.SpecialKeyV1.options)
    expect(Buffer.from(p.KEY_BYTES[key]).toString("base64")).toBe(
      p.KEY_BASE64[key],
    );
});
for (const [file, schema, types] of [
  [
    "ws-requests",
    p.RequestV1,
    "events.sub events.unsub term.sub term.unsub term.release term.acquire term.input term.key term.resize term.scroll",
  ],
  [
    "ws-pushes",
    p.PushV1,
    "hello ack error event events.gap term.opened term.frame term.history term.reset term.closed",
  ],
  [
    "webview-bridge",
    p.WebViewBridgeV1,
    "init style mode screen reset ready rendered grid input scroll selection",
  ],
] as const) {
  const rows: Record<string, unknown>[] = JSON.parse(read(file));
  it(file + " covers every branch", () =>
    expect(rows.map((r) => r.type).sort()).toEqual(types.split(" ").sort()),
  );
  for (const row of rows)
    it(file + " " + row.type, () => {
      expect(schema.parse(row)).toEqual(row);
      expect(schema.safeParse({ ...row, token: "unexpected" }).success).toBe(
        false,
      );
    });
}
it("rejects invalid WS geometry, lease counters, cursors and screens", () => {
  const base = { sid: "s", rid: "r", n: "1", lease: "l" };
  for (const req of [
    { ...base, type: "term.resize", cols: 4096, rows: 65 },
    { ...base, type: "term.resize", cols: 0, rows: 1 },
    { ...base, type: "term.resize", cols: 1.5, rows: 1 },
    { ...base, type: "term.input", n: "0", text: "a" },
    { ...base, type: "term.input", text: "🌍".repeat(4097) },
    { ...base, type: "term.scroll", direction: "up", lines: 101 },
    { ...base, type: "term.key", key: "ctrl+d" },
    {
      rid: "r",
      type: "events.sub",
      sessionId: "s",
      after: { ...snapshot.cursor, revision: "1" },
    },
  ])
    expect(p.RequestV1.safeParse(req).success).toBe(false);
  const frame = JSON.parse(read("ws-pushes")).find(
    (r: p.PushV1) => r.type === "term.frame",
  );
  for (const patch of [
    { full: false },
    { bytes: "%bad" },
    { sourceHeight: 4097 },
    { sequence: 5 },
  ])
    expect(
      p.PushV1.safeParse({ ...frame, screen: { ...frame.screen, ...patch } })
        .success,
    ).toBe(false);
});
it("rejects forged WebView payload fields, wrong direction and oversized selections", () => {
  const m = {
    v: 1,
    viewId: "v",
    seq: "1",
    epoch: "2",
    type: "selection",
    payload: { text: "a" },
  };
  expect(p.NativeToWebViewV1.safeParse(m).success).toBe(false);
  for (const payload of [
    { text: "a", lease: "l" },
    { text: "a".repeat(65537) },
  ])
    expect(p.WebViewToNativeV1.safeParse({ ...m, payload }).success).toBe(
      false,
    );
});
it("requires HTTPS origin, canonical secrets, UTC expiry and SHA-256 pin", () => {
  expect(p.PairingQrV1.parse(qr)).toEqual(qr);
  for (const patch of [
    { origin: "http://example.org" },
    { origin: "https://a@b" },
    { origin: "https://example.org/path" },
    { spkiSha256: "abcd" },
    { code: "abc" },
    { code: qr.code + "==" },
    { expiresAt: "2030-01-01" },
    { v: 2 },
  ])
    expect(p.PairingQrV1.safeParse({ ...qr, ...patch }).success).toBe(false);
});
const endpoints: [string, ZodType, object, ZodType, unknown][] = [
  ["health", p.HealthRequest, {}, p.HealthResponse, { ready: true, v: 1 }],
  [
    "pair",
    p.PairRequest,
    { deviceName: "phone", code: qr.code },
    p.PairResponse,
    {
      deviceId: "device",
      token: Buffer.alloc(32).toString("base64url"),
      expiresAt: qr.expiresAt,
      scopes: ["read"],
    },
  ],
  [
    "revoke",
    p.RevokeDeviceRequest,
    {},
    p.RevokeDeviceResponse,
    { revoked: true },
  ],
  ["snapshot", p.SnapshotRequest, {}, p.SnapshotResponse, snapshot],
  ["agents", p.ListAgentsRequest, {}, p.ListAgentsResponse, { agents: [] }],
  ["agent", p.GetAgentRequest, {}, p.GetAgentResponse, snapshot.agents[0]],
  [
    "read",
    p.ReadAgentRequest,
    { lines: "40" },
    p.ReadAgentResponse,
    { text: "", truncated: false },
  ],
  [
    "start",
    p.StartAgentRequest,
    { program: "codex", panelId: "p", task: "test" },
    p.StartAgentResponse,
    { panelId: "p", confirmation: "launched", interactiveReady: false },
  ],
  [
    "send",
    p.SendAgentRequest,
    { text: "hello" },
    p.SendAgentResponse,
    { state: "working", inputStatus: "accepted" },
  ],
  [
    "keys",
    p.SendKeysRequest,
    { keys: ["enter"], expectedSequence: "5", expectedStatus: "blocked" },
    p.SendKeysResponse,
    { inputStatus: "accepted", recordsAccepted: 1, cleanupStatus: "confirmed" },
  ],
  [
    "workspace",
    p.CreateWorkspaceRequest,
    { label: "工作" },
    p.CreateWorkspaceResponse,
    { workspaceId: "w" },
  ],
  [
    "tab",
    p.CreateTabRequest,
    { label: "Tab", workspaceId: "w" },
    p.CreateTabResponse,
    { tabId: "t" },
  ],
  [
    "panel",
    p.CreatePanelRequest,
    { direction: "right", panelId: "p" },
    p.CreatePanelResponse,
    { panelId: "new" },
  ],
  [
    "preview",
    p.ClosePreviewRequest,
    {},
    p.ClosePreviewResponse,
    {
      confirmId: "c",
      revision: "5",
      targets: [{ id: "t", kind: "terminal", label: null }],
    },
  ],
  [
    "close",
    p.CloseRequest,
    { confirmId: "c" },
    p.CloseResponse,
    { state: "pending", operationId: "o" },
  ],
];
it.each(endpoints)(
  "validates REST %s and forbids extra fields",
  (_, request, body, response, data) => {
    expect(request.safeParse(body).success).toBe(true);
    expect(request.safeParse({ ...body, exec: "no" }).success).toBe(false);
    expect(response.parse({ requestId: "r", data })).toEqual({
      requestId: "r",
      data,
    });
  },
);
it.each(["a\n", "a\u0000", "\u0085", "-option", "a".repeat(81), " "])(
  "rejects unsafe label %j",
  (label) => {
    expect(p.CreateWorkspaceRequest.safeParse({ label }).success).toBe(false);
    expect(
      p.PairRequest.safeParse({ code: qr.code, deviceName: label }).success,
    ).toBe(false);
  },
);
it("bounds REST query, key count, programs and UTF-8 bytes", () => {
  expect(p.ReadAgentRequest.parse({}).lines).toBe(40);
  for (const lines of [0, 501, "1e2", "02", 1.5])
    expect(p.ReadAgentRequest.safeParse({ lines }).success).toBe(false);
  for (const text of ["", "🌍".repeat(4097)]) {
    expect(p.SendAgentRequest.safeParse({ text }).success).toBe(false);
    expect(
      p.StartAgentRequest.safeParse({
        panelId: "p",
        program: "codex",
        task: text,
      }).success,
    ).toBe(false);
  }
  expect(
    p.SendAgentRequest.safeParse({ text: "🌍".repeat(4096) }).success,
  ).toBe(true);
  for (const program of ["--exec", "/bin/sh", "a b"])
    expect(
      p.StartAgentRequest.safeParse({ panelId: "p", program }).success,
    ).toBe(false);
  for (const keys of [[], Array(65).fill("tab")])
    expect(
      p.SendKeysRequest.safeParse({
        keys,
        expectedSequence: "5",
        expectedStatus: "idle",
      }).success,
    ).toBe(false);
});
it("validates write headers and errors", () => {
  const headers = { "idempotency-key": crypto.randomUUID(), "if-match": '"5"' };
  expect(p.WriteHeaders.parse(headers)).toEqual(headers);
  expect(
    p.WriteHeaders.safeParse({ ...headers, "if-match": "5" }).success,
  ).toBe(false);
  expect(
    p.ErrorEnvelope.safeParse({
      requestId: "r",
      error: {
        code: "BUSY",
        message: "busy",
        retryable: false,
        delivery: "none",
      },
    }).success,
  ).toBe(true);
});
