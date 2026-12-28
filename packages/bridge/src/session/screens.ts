import { randomUUID } from "node:crypto";
import {
  MAX_FPS,
  MAX_CONN_QUEUE_BYTES,
  type PushV1,
  type UpstreamTerminalV1,
} from "@orchbee-mobile/protocol";
export type Push = (
  message: Extract<PushV1, { type: `term.${string}` }>,
) => void;
type Entry = { record: UpstreamTerminalV1; streamId: string; size: number };
// Keep the frame clock across stream changes. Only adjacent full frames can replace each other.
export class Screens {
  private queue: Entry[] = [];
  private bytes = 0;
  private timer: NodeJS.Timeout | undefined;
  private next = 0;
  private streamId = "";
  constructor(
    private sid: string,
    private push: Push,
    private overflow: () => void,
  ) {}
  clear() {
    clearTimeout(this.timer);
    this.timer = undefined;
    this.queue = [];
    this.bytes = 0;
  }
  freeze(reason: string) {
    this.clear();
    this.push({
      type: "term.reset",
      sid: this.sid,
      streamId: this.streamId,
      reason,
    });
  }
  add(record: UpstreamTerminalV1) {
    if (record.kind === "opened") {
      this.clear();
      this.streamId = randomUUID();
    }
    const prior = this.queue.at(-1);
    if (
      record.kind === "frame" &&
      prior?.record.kind === "frame" &&
      prior.record.result.generation === record.result.generation
    ) {
      this.queue.pop();
      this.bytes -= prior.size;
    }
    const size =
      record.kind === "frame" || record.kind === "history"
        ? record.result.bytes.length + 256
        : 256;
    if (this.bytes + size > MAX_CONN_QUEUE_BYTES) {
      this.clear();
      this.overflow();
      return;
    }
    this.bytes += size;
    this.queue.push({ record, streamId: this.streamId, size });
    this.drain();
  }
  private drain() {
    while (this.queue.length && !this.timer) {
      const { record: r, streamId, size } = this.queue[0]!;
      if (r.kind === "frame") {
        const wait = this.next - Date.now();
        if (wait > 0) {
          this.timer = setTimeout(() => {
            this.timer = undefined;
            this.drain();
          }, wait);
          return;
        }
        this.next = Date.now() + 1000 / MAX_FPS;
      }
      this.queue.shift();
      this.bytes -= size;
      const base = { sid: this.sid, streamId };
      switch (r.kind) {
        case "opened":
          this.push({ ...base, type: "term.opened", mode: r.result.mode });
          break;
        case "frame":
          this.push({ ...base, type: "term.frame", screen: r.result });
          break;
        case "history":
          this.push({ ...base, type: "term.history", screen: r.result });
          break;
        case "reset":
        case "closed":
          this.push({
            ...base,
            type: r.kind === "closed" ? "term.closed" : "term.reset",
            reason: r.result.reason,
          });
          break;
      }
    }
  }
}
