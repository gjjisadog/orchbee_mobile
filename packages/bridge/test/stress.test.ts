import { afterEach, expect, it, vi } from "vitest";
import { WebSocket } from "ws";
import { MAX_CONN_QUEUE_BYTES, type PushV1 } from "@orchbee-mobile/protocol";
import { sender } from "../src/http/ws.js";
import { TerminalMux } from "../src/index.js";
import { closed, control, frame, id, mock } from "./mock.js";

afterEach(() => {
  vi.useRealTimers();
});

function slowSocket() {
  const close = vi.fn();
  const sent: PushV1[] = [];
  let resume: () => void;
  const ws = {
    readyState: WebSocket.OPEN,
    once: vi.fn(),
    send(text: string, callback: () => void) {
      sent.push(JSON.parse(text));
      resume = callback;
    },
  };
  return {
    push: sender(ws as unknown as WebSocket, close),
    close,
    sent,
    drain: () => resume(),
  };
}

it("coalesces four 200 fps sources to 20 fps each, prioritizes ack and releases every lease", async () => {
  vi.useFakeTimers({ toFake: ["Date", "setTimeout", "clearTimeout"] });
  const { client, children } = mock((c) => {
    c.send({
      ...control,
      source: { ...control.source, terminalId: c.args[5] },
    });
    c.stdin.on("data", () => {
      c.send(closed);
      c.finish();
    });
  });
  const mux = new TerminalMux(client);
  const socket = slowSocket();
  const views = Array.from({ length: 4 }, (_, i) => ({
    connectionId: "c",
    deviceId: "d",
    sid: String(i),
    terminalId: id(i + 10),
    cols: 120,
    rows: 40,
  }));
  const frames: number[][] = views.map(() => []);
  await Promise.all(
    views.map((v, i) =>
      mux.acquire(v, (m) => {
        if (m.type === "term.frame") {
          frames[i]!.push(Number(m.screen.sequence));
          socket.push(m);
        }
      }),
    ),
  );
  expect(children).toHaveLength(4);
  const bytes = Buffer.alloc(8192, 65).toString("base64");
  for (let n = 1; n <= 200; n++) {
    for (const child of children)
      child.send({
        ...frame,
        result: { ...frame.result, bytes, sequence: String(n) },
      });
    vi.advanceTimersByTime(5);
  }
  for (const stream of frames)
    expect(stream).toEqual([
      1,
      ...Array.from({ length: 20 }, (_, i) => (i + 1) * 10),
    ]);
  socket.push({ type: "ack", rid: "r", sid: "0" });
  socket.drain();
  expect(socket.sent[1]).toMatchObject({
    type: "term.frame",
    sid: "0",
    screen: { sequence: "200" },
  });
  socket.drain();
  expect(socket.sent[2]).toMatchObject({ type: "ack", rid: "r" });
  for (let i = 0; i < 3; i++) socket.drain();
  expect(socket.sent.slice(3).map((m) => "sid" in m && m.sid)).toEqual([
    "1",
    "2",
    "3",
  ]);
  expect(socket.close).not.toHaveBeenCalled();
  expect(views.every((v) => mux.hasActiveLease(v.terminalId))).toBe(true);
  await mux.unsubscribe("c", "0");
  await mux.disconnect("c");
  expect(views.some((v) => mux.hasActiveLease(v.terminalId))).toBe(false);
  expect(children.filter((c) => !c.done)).toHaveLength(0);
});

it("counts in-flight and queued frames across streams against 16 MiB", () => {
  vi.useFakeTimers();
  const socket = slowSocket();
  expect(MAX_CONN_QUEUE_BYTES).toBe(16 * 1024 * 1024);
  const bytes = "A".repeat(4 * 1024 * 1024 - 512);
  for (let i = 0; i < 4; i++)
    socket.push({
      type: "term.frame",
      sid: String(i),
      streamId: "s",
      screen: { ...frame.result, bytes },
    });
  expect(socket.close).not.toHaveBeenCalled();
  socket.push({
    type: "term.frame",
    sid: "1",
    streamId: "new",
    screen: { ...frame.result, bytes: "A".repeat(2048) },
  });
  expect(socket.close).toHaveBeenCalledWith(1013);
});

it("closes stalled sends after five seconds", () => {
  vi.useFakeTimers();
  const socket = slowSocket();
  socket.push({
    type: "term.frame",
    sid: "0",
    streamId: "s",
    screen: frame.result,
  });
  vi.advanceTimersByTime(4999);
  expect(socket.close).not.toHaveBeenCalled();
  vi.advanceTimersByTime(1);
  expect(socket.close).toHaveBeenCalledWith(1013);
});
