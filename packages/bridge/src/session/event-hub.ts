import {
  compareCursorSameEpoch as compare,
  MAX_EVENT_RING_BYTES,
  MAX_EVENT_RING_ITEMS,
  Cursor,
  type PushV1,
  type UpstreamEventsV1,
} from "@orchbee-mobile/protocol";
import type { OrchbeeClient } from "../cli/orchbee-client.js";
import type { Running } from "../cli/runner.js";
import { BridgeError } from "../error.js";
import { projectSnapshot } from "./projector.js";
type Event = Extract<PushV1, { type: "event" }>;
type Gap = Extract<PushV1, { type: "events.gap" }>;
type Subscriber = {
  after: Cursor;
  onEvent: (e: Event) => void;
  onGap: (g: Gap) => void;
};
type Source = Pick<
  OrchbeeClient,
  "subscribeEvents" | "getSnapshot" | "listAgents"
>;
export class EventHub {
  private proc: Running | undefined;
  private session: string | undefined;
  private latest: Cursor | undefined;
  private floor: Cursor | undefined;
  private ring: { event: Event; size: number }[] = [];
  private bytes = 0;
  private readers = new Set<Subscriber>();
  private waiting = new Set<(ok: boolean) => void>();
  private timer: NodeJS.Timeout | undefined;
  private opening: NodeJS.Timeout | undefined;
  private closing: Promise<void> | undefined;
  private delay = 1000;
  private stopped = false;
  private version = 0;
  private opened = false;
  constructor(private client: Source) {}
  get sessionId() {
    return this.opened ? this.session : undefined;
  }
  get ready() {
    return this.opened;
  }
  private notify(ok: boolean) {
    for (const f of this.waiting) f(ok);
    this.waiting.clear();
  }
  private reset(reason: string) {
    this.version++;
    this.latest = this.floor = undefined;
    this.bytes = 0;
    this.ring = [];
    const readers = [...this.readers];
    this.readers.clear();
    for (const s of readers) s.onGap({ type: "events.gap", reason });
  }
  private disconnect(reason?: string) {
    clearTimeout(this.opening);
    const p = this.proc;
    this.proc = undefined;
    this.closing = p?.stop();
    this.opened = false;
    this.version++;
    if (reason) this.reset(reason);
    this.notify(false);
    const retry = () => {
      if (this.stopped || this.timer) return;
      this.timer = setTimeout(() => {
        this.timer = undefined;
        this.connect();
      }, this.delay);
      this.delay = Math.min(this.delay * 2, 30000);
    };
    if (this.closing)
      void this.closing.then(() => {
        this.closing = undefined;
        retry();
      });
    else retry();
  }
  private connect() {
    if (this.proc || this.stopped || this.timer) return;
    try {
      const p = this.client.subscribeEvents(this.latest, (r) => {
        if (this.proc === p) this.consume(r);
      });
      this.proc = p;
      this.opening = setTimeout(() => this.disconnect(), 5000);
      p.done.then(
        () => {
          if (this.proc === p) this.disconnect();
        },
        (e: BridgeError) => {
          if (this.proc === p)
            this.disconnect(
              e.code === "BAD_REQUEST" || e.code === "CONFLICT"
                ? "cursor-rejected"
                : undefined,
            );
        },
      );
    } catch {
      this.disconnect();
    }
  }
  async start() {
    if (this.opened) return;
    if (this.stopped || this.timer || this.closing)
      throw new BridgeError("UPSTREAM_UNAVAILABLE");
    const ok = await new Promise<boolean>((resolve) => {
      this.waiting.add(resolve);
      this.connect();
    });
    if (!ok) throw new BridgeError("UPSTREAM_UNAVAILABLE");
  }
  private consume(r: UpstreamEventsV1) {
    if (r.kind === "closed")
      return this.disconnect(
        r.result.reason === "history-lost" ? "history-lost" : undefined,
      );
    const o = r.result.outcome;
    if (r.source.sessionId !== r.result.sessionId)
      return this.disconnect("session-mismatch");
    if (r.kind === "gap" || o.kind === "gap" || (o.kind === "events" && o.gap))
      return this.disconnect("history-lost");
    if (o.kind === "failed")
      return this.disconnect(
        [
          "cursor-epoch",
          "cursor-ahead",
          "source-changed",
          "session-mismatch",
        ].includes(o.reason)
          ? o.reason
          : undefined,
      );
    if (o.kind === "closed") return this.disconnect();
    const c = o.cursor;
    if (r.kind === "opened" && o.kind === "opened" && !this.opened) {
      if (
        this.latest &&
        (this.session !== r.source.sessionId ||
          this.latest.epoch !== c.epoch ||
          compare(this.latest, c) !== 0)
      )
        this.reset("baseline-changed");
      this.session = r.source.sessionId;
      this.latest = c;
      this.floor ??= c;
      clearTimeout(this.opening);
      this.opened = true;
      this.notify(true);
      return;
    }
    if (
      !this.opened ||
      this.session !== r.source.sessionId ||
      this.latest?.epoch !== c.epoch ||
      r.kind !== "event" ||
      o.kind === "opened"
    )
      return this.disconnect("baseline-changed");
    this.delay = 1000;
    const items =
      o.kind === "matched" ? [o.event] : o.kind === "events" ? o.events : [];
    const batch: Event[] = [];
    let last = this.latest;
    for (const e of items) {
      const cursor =
        o.kind === "matched"
          ? c
          : e.position.kind === "journal"
            ? e.position.cursor
            : null;
      if (!cursor || cursor.epoch !== c.epoch || compare(cursor, c) > 0)
        return this.disconnect("invalid-batch");
      if (compare(cursor, this.latest) <= 0) continue;
      if (compare(cursor, last) <= 0) return this.disconnect("invalid-batch");
      last = cursor;
      batch.push({
        type: "event",
        cursor,
        name: e.event,
        ...(e.workspaceId ? { workspaceId: e.workspaceId } : {}),
        ...("panel" in e.data ? { panelId: e.data.panel.panelId } : {}),
      });
    }
    if (compare(c, this.latest) <= 0) return;
    this.latest = c;
    for (const event of batch) {
      const size = Buffer.byteLength(JSON.stringify(event));
      this.ring.push({ event, size });
      this.bytes += size;
      while (
        this.ring.length > MAX_EVENT_RING_ITEMS ||
        this.bytes > MAX_EVENT_RING_BYTES
      ) {
        const old = this.ring.shift()!;
        this.floor = old.event.cursor;
        this.bytes -= old.size;
      }
    }
    for (const event of batch)
      for (const s of this.readers) this.deliver(s, event);
  }
  private deliver(s: Subscriber, event: Event) {
    if (compare(event.cursor, s.after) > 0) {
      s.after = event.cursor;
      s.onEvent(event);
    }
  }
  private covers(c: Cursor) {
    return (
      this.floor &&
      this.latest &&
      this.latest.epoch === c.epoch &&
      compare(c, this.floor) >= 0 &&
      compare(c, this.latest) <= 0
    );
  }
  async getConsistentSnapshot() {
    await this.start();
    const cursor = this.latest,
      version = this.version;
    if (!this.opened || !cursor) throw new BridgeError("UPSTREAM_UNAVAILABLE");
    const [s, rows] = await Promise.all([
      this.client.getSnapshot(),
      this.client.listAgents(this.session),
    ]);
    if (
      !this.opened ||
      s.sessionId !== this.session ||
      version !== this.version ||
      !this.covers(cursor)
    )
      throw new BridgeError("UPSTREAM_UNAVAILABLE");
    return projectSnapshot(s, rows, cursor);
  }
  subscribe(
    after: Cursor,
    onEvent: Subscriber["onEvent"],
    onGap: Subscriber["onGap"],
  ) {
    const s = { after: Cursor.parse(after), onEvent, onGap };
    if (!this.covers(after))
      onGap({ type: "events.gap", reason: "cursor-unavailable" });
    else {
      this.readers.add(s);
      for (const { event } of this.ring) this.deliver(s, event);
    }
    return () => {
      this.readers.delete(s);
    };
  }
  async shutdown() {
    this.stopped = true;
    clearTimeout(this.timer);
    clearTimeout(this.opening);
    this.opened = false;
    this.notify(false);
    this.reset("shutdown");
    const p = this.proc;
    this.proc = undefined;
    await (p?.stop() ?? this.closing);
  }
}
