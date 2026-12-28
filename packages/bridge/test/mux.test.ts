import { it, expect, vi, afterEach } from "vitest";
import {
  SpecialKeyV1,
  KEY_BASE64,
  type PushV1,
} from "@orchbee-mobile/protocol";
import { TerminalMux } from "../src/index.js";
import {
  mock,
  tid,
  control,
  observe,
  closed,
  frame,
  reply,
  reset,
  history,
  get,
  tick,
  type Child,
} from "./mock.js";
const a = {
    deviceId: "a",
    connectionId: "a",
    sid: "s",
    terminalId: tid,
    cols: 120,
    rows: 40,
  },
  b = { ...a, deviceId: "b", connectionId: "b" };
const approval = {
  keys: ["enter" as const],
  expectedStatus: "blocked" as const,
  expectedSequence: "9007199254740993",
};
function setup(
  options: {
    fail?: boolean;
    manual?: boolean;
    hang?: boolean;
    missing?: boolean;
  } = {},
) {
  const controls: Child[] = [],
    views: Child[] = [];
  const { client, children } = mock((c) => {
    if (c.args.includes("get")) {
      c.send(
        options.missing
          ? {
              ...get,
              result: {
                ...get.result,
                agent: { ...get.result.agent, terminal: null },
              },
            }
          : get,
      );
      c.finish();
      return;
    }
    if (c.args.includes("observe")) {
      views.push(c);
      c.send(observe);
      c.send(frame);
      return;
    }
    controls.push(c);
    if (options.fail && c.args.includes("--takeover")) {
      c.send({
        ...closed,
        result: { reason: "rejected", cleanup: "not-attached" },
      });
      c.finish(1);
      return;
    }
    c.send(control);
    let n = 0;
    c.stdin.on("data", (data) => {
      const r = JSON.parse(data.toString());
      if (r.type === "terminal.release") {
        if (!options.hang) {
          c.send(closed);
          c.finish();
        }
        return;
      }
      if (options.manual) return;
      const operation = r.type.slice(9);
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
                acceptedBytes: r.text
                  ? Buffer.byteLength(r.text)
                  : Buffer.byteLength(r.bytes, "base64"),
              };
      c.send({
        ...reply,
        result: { ordinal: String(++n), operation, outcome },
      });
    });
  });
  return { mux: new TerminalMux(client), controls, views, children };
}
const write = (lease: string, n: number, text = "x") => ({
  type: "term.input" as const,
  rid: "r" + n,
  sid: "s",
  lease,
  n: String(n),
  text,
});
afterEach(() => {
  vi.useRealTimers();
});
it("shares one observe and replays the latest source-size frame without resize", async () => {
  const { mux, views } = setup();
  const push = vi.fn();
  const off1 = await mux.observe(a, vi.fn()),
    off2 = await mux.observe(b, push);
  expect(views).toHaveLength(1);
  expect(push.mock.calls[1]?.[0].screen.sourceWidth).toBe(80);
  expect(views[0]!.input).toBe("");
  await off1();
  expect(views[0]!.done).toBe(false);
  await off2();
  expect(views[0]!.done).toBe(true);
});
it.each([false, true])(
  "freezes and reobserves on takeover (failure=%s)",
  async (fail) => {
    const { mux, children, controls } = setup({ fail });
    const push = vi.fn();
    const token = await mux.acquire(a, push);
    expect(controls[0]!.args).not.toContain("--takeover");
    await expect(mux.acquire(b)).rejects.toMatchObject({
      code: "BUSY",
      occupant: { deviceId: "a" },
    });
    await expect(mux.guardedAgentSend(tid, "x")).rejects.toThrow("BUSY");
    await expect(mux.guardedAgentSendKeys(tid, approval)).rejects.toThrow(
      "BUSY",
    );
    const p = mux.acquire({ ...b, takeover: true });
    if (fail) await expect(p).rejects.toThrow("BUSY");
    else await p;
    expect(controls[1]!.args).toContain("--takeover");
    expect(controls[0]!.done).toBe(true);
    expect(push.mock.calls.map(([v]) => v.type)).toEqual([
      "term.opened",
      "term.reset",
      "term.opened",
      "term.frame",
    ]);
    expect(push.mock.calls[2]?.[0].mode).toBe("observe");
    await expect(mux.write("a", write(token, 1))).rejects.toThrow(
      "STALE_WRITE",
    );
    expect(mux.hasActiveLease(tid)).toBe(!fail);
    await mux.shutdown();
    expect(children.every((c) => c.done)).toBe(true);
  },
);
it("checks owner, contiguous sequence, all eight keys, resize, scroll and release", async () => {
  const { mux, controls, children } = setup();
  const lease = await mux.acquire(a);
  await expect(mux.write("b", write(lease, 1))).rejects.toThrow("STALE_WRITE");
  await expect(mux.write("a", write(lease, 2))).rejects.toThrow("STALE_WRITE");
  expect(await mux.write("a", write(lease, 1, "🐝"))).toBe(4);
  await expect(mux.write("a", write(lease, 1))).rejects.toThrow("STALE_WRITE");
  const base = { sid: "s", lease, rid: "r" };
  for (const [i, key] of SpecialKeyV1.options.entries())
    await mux.write("a", { ...base, type: "term.key", n: String(i + 2), key });
  await mux.write("a", {
    ...base,
    type: "term.resize",
    n: "10",
    cols: 90,
    rows: 20,
  });
  await mux.write("a", {
    ...base,
    type: "term.scroll",
    n: "11",
    direction: "up",
    lines: 1,
  });
  await mux.disconnect("a");
  const rows = controls[0]!.input
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
  expect(rows.slice(1, 9)).toEqual(
    Object.values(KEY_BASE64).map((bytes) => ({
      type: "terminal.input",
      bytes,
    })),
  );
  expect(rows.at(-1)).toEqual({ type: "terminal.release" });
  expect(controls[0]!.stdin.writableEnded).toBe(true);
  expect(children.every((c) => c.done && !c.args.includes("close"))).toBe(true);
});
it.each([
  [32, 1],
  [4, 16384],
])("bounds outstanding FIFO at %i items of %i bytes", async (count, size) => {
  const { mux, controls } = setup({ manual: true });
  const token = await mux.acquire(a);
  const pending = Promise.allSettled(
    Array.from({ length: count }, (_, i) =>
      mux.write("a", write(token, i + 1, "x".repeat(size))),
    ),
  );
  await expect(mux.write("a", write(token, count + 1))).rejects.toThrow(
    "RATE_LIMITED",
  );
  expect(controls[0]!.input.trim().split("\n")).toHaveLength(1);
  await mux.disconnect("a");
  expect((await pending).every((r) => r.status === "rejected")).toBe(true);
  expect(controls[0]!.done).toBe(true);
});
it.each([
  [{ outcome: { kind: "input-accepted", acceptedBytes: 1 } }, "PARTIAL"],
  [
    {
      outcome: {
        kind: "failed",
        reason: "io",
        acceptedBytes: 1,
        deliveryMayBeUnknown: true,
      },
    },
    "UNKNOWN",
  ],
  [{ outcome: { kind: "outcome-unknown" } }, "UNKNOWN"],
  [{ ordinal: "2" }, "UNKNOWN"],
  [{ operation: "resize" }, "UNKNOWN"],
] as const)(
  "never retries partial, unknown or unrelated receipts %#",
  async (change, code) => {
    const { mux, controls } = setup({ manual: true });
    const lease = await mux.acquire(a);
    const pending = mux.write("a", write(lease, 1, "ab"));
    await tick();
    controls[0]!.send({ ...reply, result: { ...reply.result, ...change } });
    await expect(pending).rejects.toMatchObject({ code });
    await expect(mux.write("a", write(lease, 2))).rejects.toThrow(
      "STALE_WRITE",
    );
    await mux.shutdown();
    expect(controls[0]!.input.match(/terminal.input/g)).toHaveLength(1);
  },
);
it("paces frames at 20 fps without merging across history, reset or generation", async () => {
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout", "Date"] });
  const { mux, views } = setup();
  const received: PushV1[] = [];
  await mux.observe(a, (e) => received.push(e));
  const send = (n: number, g = 2) =>
    views[0]!.send({
      ...frame,
      result: { ...frame.result, sequence: String(n), generation: String(g) },
    });
  send(2);
  send(3);
  views[0]!.send(history);
  send(4);
  views[0]!.send(reset);
  send(5);
  send(6, 3);
  vi.advanceTimersByTime(49);
  expect(received.length).toBe(2);
  vi.advanceTimersByTime(1);
  expect(received.length).toBe(4);
  vi.advanceTimersByTime(150);
  expect(
    received.map((e) => (e.type === "term.frame" ? e.screen.sequence : e.type)),
  ).toEqual([
    "term.opened",
    "1",
    "3",
    "term.history",
    "4",
    "term.reset",
    "5",
    "6",
  ]);
  await mux.shutdown();
});
it("renews on heartbeat and releases after expiry", async () => {
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
  const { mux, controls } = setup();
  await mux.acquire(a);
  vi.advanceTimersByTime(20000);
  mux.heartbeat("a");
  vi.advanceTimersByTime(20000);
  expect(mux.hasActiveLease(tid)).toBe(true);
  await vi.advanceTimersByTimeAsync(10000);
  await tick();
  expect(controls[0]!.done).toBe(true);
  await mux.shutdown();
});
it("forces cleanup on missing closed", async () => {
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
  const { mux, controls } = setup({ hang: true });
  await mux.acquire(a);
  const result = expect(mux.release("a", "s")).rejects.toThrow(
    "CLEANUP_UNKNOWN",
  );
  await vi.advanceTimersByTimeAsync(2001);
  await result;
  expect(controls[0]!.done).toBe(true);
  await mux.shutdown();
});
it.each([
  { missing: true },
  { expectedStatus: "working" as const },
  { expectedSequence: "9007199254740992" },
])("refuses stale approvals %#", async (change) => {
  const { mux, children } = setup({ missing: "missing" in change });
  const req = "missing" in change ? approval : { ...approval, ...change };
  await expect(mux.guardedAgentSendKeys(tid, req)).rejects.toMatchObject({
    status: 409,
  });
  expect(children).toHaveLength(1);
});
it("ends both observe and control on one connection, even during concurrent acquisition", async () => {
  const { mux, children } = setup();
  await mux.observe(a, vi.fn());
  await mux.observe({ ...a, sid: "other", cols: 90 }, vi.fn());
  const first = mux.acquire(a),
    second = mux.acquire(b);
  await first;
  await expect(second).rejects.toThrow("BUSY");
  await mux.disconnect("a");
  expect(mux.hasActiveLease(tid)).toBe(false);
  expect(children.every((c) => c.done)).toBe(true);
});
it("ignores acquire as an input receipt and sends the next FIFO operation only after its predecessor", async () => {
  const { mux, controls } = setup({ manual: true });
  const lease = await mux.acquire(a);
  const one = mux.write("a", write(lease, 1)),
    two = mux.write("a", write(lease, 2));
  const c = controls[0]!;
  await tick();
  c.send({
    ...reply,
    result: {
      operation: "acquire",
      ordinal: "0",
      outcome: { kind: "rejected", reason: "busy" },
    },
  });
  await tick();
  expect(c.input.trim().split("\n")).toHaveLength(1);
  c.send(reply);
  await one;
  await tick();
  expect(c.input.trim().split("\n")).toHaveLength(2);
  c.send({ ...reply, result: { ...reply.result, ordinal: "2" } });
  await two;
  await mux.shutdown();
});
it("disconnect during a stalled open cancels the child without a late lease", async () => {
  const { client, children } = mock(() => {});
  const mux = new TerminalMux(client);
  const attempt = expect(mux.acquire(a)).rejects.toThrow();
  await tick();
  await mux.disconnect("a");
  await attempt;
  expect(mux.hasActiveLease(tid)).toBe(false);
  expect(children[0]!.done).toBe(true);
});
it("allows gateway acks before each opened and restores a new stream after clean release", async () => {
  const { mux, controls } = setup();
  const order: string[] = [],
    ids = new Set<string>();
  await mux.observe(
    a,
    (m) => {
      if (m.type === "term.opened") {
        order.push(m.mode);
        ids.add(m.streamId);
      }
    },
    () => order.push("sub"),
  );
  await mux.acquire(a, undefined, () => order.push("grant"));
  await mux.release("a", "s", () => order.push("release"));
  expect(order).toEqual([
    "sub",
    "observe",
    "grant",
    "control",
    "release",
    "observe",
  ]);
  expect(ids.size).toBe(3);
  expect(controls[0]!.signals).toEqual([]);
  await mux.shutdown();
});
