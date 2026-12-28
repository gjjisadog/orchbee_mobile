import { it, expect, vi, afterEach } from "vitest";
import { MAX_EVENT_RING_ITEMS, type PushV1 } from "@orchbee-mobile/protocol";
import { EventHub } from "../src/index.js";
import {
  mock,
  opened,
  event,
  batch,
  gap,
  lost,
  page,
  snapshot,
  id,
  tick,
  type Child,
} from "./mock.js";
afterEach(() => {
  vi.useRealTimers();
});
const cursor = opened.result.outcome.cursor;
function emit(c: Child, n: number) {
  const r = structuredClone(event);
  r.result.outcome.cursor.sequence = String(
    BigInt(cursor.sequence) + BigInt(n),
  );
  r.result.outcome.event.position.cursor = r.result.outcome.cursor;
  c.send(r);
}
function setup(during?: (c: Child) => void) {
  const streams: Child[] = [];
  const { client, children } = mock((c) => {
    if (c.args.includes("subscribe")) {
      streams.push(c);
      const r = structuredClone(opened);
      if (c.args.includes("--after-cursor"))
        r.result.outcome.cursor = JSON.parse(
          c.args[c.args.indexOf("--after-cursor") + 1]!,
        );
      c.send(r);
    } else {
      if (c.args.includes("snapshot")) {
        during?.(streams[0]!);
        c.send(snapshot);
      } else c.send(page);
      c.finish();
    }
  });
  return { hub: new EventHub(client), children, streams };
}
it("opens once before reads, replays a batch strictly after the pre-read watermark", async () => {
  const { hub, children, streams } = setup((c) => {
    c.send(event);
    c.send(batch);
  });
  const [s] = await Promise.all([hub.getConsistentSnapshot(), hub.start()]);
  expect(children[0]?.args).toContain("subscribe");
  expect(streams.length).toBe(1);
  expect(s.cursor).toEqual(cursor);
  const events: PushV1[] = [];
  const off = hub.subscribe(
    s.cursor,
    (e) => events.push(e),
    () => {
      throw Error();
    },
  );
  streams[0]!.send(event);
  emit(streams[0]!, 7);
  off();
  emit(streams[0]!, 8);
  expect(events.map((e) => e.type === "event" && e.cursor.sequence)).toEqual([
    "9007199254740994",
    "9007199254740995",
    "9007199254741000",
  ]);
  expect(JSON.stringify(events)).not.toContain("matchedLine");
  await hub.shutdown();
});
it("resumes from the exact JSON cursor on exit 7", async () => {
  vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
  const { hub, streams } = setup();
  await hub.start();
  const got = vi.fn(),
    onGap = vi.fn();
  hub.subscribe(cursor, got, onGap);
  streams[0]!.send(event);
  streams[0]!.finish(7);
  await tick();
  await vi.advanceTimersByTimeAsync(1000);
  expect(streams[1]!.args).toContain(
    JSON.stringify(event.result.outcome.cursor),
  );
  streams[1]!.send(event);
  streams[1]!.send(batch);
  expect(got).toHaveBeenCalledTimes(2);
  expect(onGap).not.toHaveBeenCalled();
  await hub.shutdown();
});
it.each([
  gap,
  lost,
  {
    ...event,
    result: {
      ...event.result,
      outcome: { ...event.result.outcome, cursor: { ...cursor, epoch: id(9) } },
    },
  },
])("ends subscriptions on discontinuity %#", async (record) => {
  const { hub, streams } = setup();
  await hub.start();
  const onGap = vi.fn();
  hub.subscribe(cursor, vi.fn(), onGap);
  streams[0]!.send(record);
  expect(onGap).toHaveBeenCalledWith(
    expect.objectContaining({ type: "events.gap" }),
  );
  expect(hub.ready).toBe(false);
  await hub.shutdown();
});
it("fails a snapshot crossing ring eviction, refuses stale and foreign cursors", async () => {
  const { hub } = setup((c) => {
    for (let i = 1; i <= MAX_EVENT_RING_ITEMS + 1; i++) emit(c, i);
  });
  await expect(hub.getConsistentSnapshot()).rejects.toMatchObject({
    status: 503,
    retryable: true,
  });
  const gap = vi.fn();
  hub.subscribe(cursor, vi.fn(), gap);
  hub.subscribe({ ...cursor, epoch: id(5) }, vi.fn(), gap);
  expect(gap).toHaveBeenCalledTimes(2);
  const ok = vi.fn();
  hub.subscribe(event.result.outcome.cursor, ok, gap);
  expect(ok).toHaveBeenCalledTimes(MAX_EVENT_RING_ITEMS);
  await hub.shutdown();
});
it("does not return a baseline when the stream fails during reads", async () => {
  const { hub } = setup((c) => c.send(lost));
  await expect(hub.getConsistentSnapshot()).rejects.toMatchObject({
    code: "UPSTREAM_UNAVAILABLE",
  });
  await hub.shutdown();
});
