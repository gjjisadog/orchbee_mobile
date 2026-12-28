import { randomUUID } from "node:crypto";
import * as p from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import type { OrchbeeClient } from "../cli/orchbee-client.js";
import type { TerminalStream } from "../cli/terminal.js";
import { input } from "../cli/results.js";
import { Screens, type Push } from "./screens.js";
export type View = {
  deviceId: string;
  connectionId: string;
  sid: string;
  terminalId: string;
  cols: number;
  rows: number;
};
type Write = Extract<p.RequestV1, { lease: string }>;
type Source = Pick<
  OrchbeeClient,
  | "openTerminalObserve"
  | "openTerminalControl"
  | "getAgent"
  | "sendAgent"
  | "sendAgentKeys"
>;
type Shared = {
  stream: TerminalStream;
  views: Set<Slot>;
  key: string;
  opened?: p.UpstreamTerminalV1;
  frame?: p.UpstreamTerminalV1 | undefined;
};
type Slot = View & {
  screens: Screens;
  shared?: Shared | undefined;
  active: boolean;
  opening?: TerminalStream | undefined;
};
type Lease = {
  slot: Slot;
  token: string;
  stream: TerminalStream;
  next: bigint;
  items: number;
  bytes: number;
  tail: Promise<void>;
  timer?: NodeJS.Timeout;
  frozen: boolean;
};
const slotKey = (connectionId: string, sid: string) =>
  JSON.stringify([connectionId, sid]);
export class TerminalMux {
  private slots = new Map<string, Slot>();
  private shared = new Map<string, Shared>();
  private leases = new Map<string, Lease>();
  private locks = new Map<string, Promise<void>>();
  // One instance per configured session.
  constructor(private client: Source) {}
  private exclusive<T>(id: string, f: () => Promise<T>) {
    const before = this.locks.get(id) ?? Promise.resolve();
    const result = before.then(f);
    const tail = result
      .then(
        () => {},
        () => {},
      )
      .finally(() => {
        if (this.locks.get(id) === tail) this.locks.delete(id);
      });
    this.locks.set(id, tail);
    return result;
  }
  private slot(v: View, push: Push) {
    const key = slotKey(v.connectionId, v.sid);
    if (this.slots.has(key)) throw new BridgeError("CONFLICT");
    const s: Slot = {
      ...v,
      active: true,
      screens: new Screens(v.sid, push, () => {
        s.screens.freeze("overload");
        void this.unsubscribe(v.connectionId, v.sid).catch(() => {});
      }),
    };
    this.slots.set(key, s);
    return s;
  }
  async observe(v: View, push: Push, onOpened?: () => void) {
    const s = this.slot(v, (message) => {
      if (message.type === "term.opened" && onOpened) {
        onOpened();
        onOpened = undefined;
      }
      push(message);
    });
    try {
      await this.attach(s);
    } catch (e) {
      await this.unsubscribe(v.connectionId, v.sid);
      throw e;
    }
    return () => this.unsubscribe(v.connectionId, v.sid);
  }
  private async attach(s: Slot) {
    if (!s.active || s.shared) return;
    const { terminalId, cols, rows } = s,
      key = JSON.stringify([terminalId, cols, rows]);
    let shared = this.shared.get(key);
    if (!shared) {
      const stream = this.client.openTerminalObserve(
        terminalId,
        cols,
        rows,
        (r) => {
          if (!shared || this.shared.get(key) !== shared) return;
          if (r.kind === "opened") shared.opened = r;
          if (r.kind === "frame") shared.frame = r;
          if (r.kind === "reset") shared.frame = undefined;
          for (const view of shared.views) {
            view.screens.add(r);
            if (r.kind === "closed") view.shared = undefined;
          }
          if (r.kind === "closed") this.shared.delete(key);
        },
      );
      shared = { stream, key, views: new Set() };
      this.shared.set(key, shared);
    }
    shared.views.add(s);
    s.shared = shared;
    if (shared.opened) s.screens.add(shared.opened);
    if (shared.frame) s.screens.add(shared.frame);
    try {
      await shared.stream.ready;
    } catch (e) {
      await this.detach(s);
      throw e;
    }
  }
  private async detach(s: Slot) {
    const shared = s.shared;
    if (!shared) return;
    s.shared = undefined;
    shared.views.delete(s);
    if (!shared.views.size) {
      this.shared.delete(shared.key);
      await shared.stream.stop();
    }
  }
  private async restore(s: Slot) {
    try {
      await this.attach(s);
    } catch {
      if (s.active)
        s.screens.add({
          schema: "orchbee.terminal.stream",
          version: 1,
          kind: "closed",
          result: { reason: "service-unavailable", cleanup: "not-attached" },
        });
    }
  }
  hasActiveLease(terminalId: string) {
    return this.leases.has(terminalId);
  }
  private available(id: string) {
    const l = this.leases.get(id);
    if (l)
      throw new BridgeError("BUSY", "none", undefined, {
        deviceId: l.slot.deviceId,
        sid: l.slot.sid,
      });
  }
  acquire(
    v: View & { takeover?: boolean },
    push: Push = () => {},
    onGranted?: (lease: string) => void,
  ) {
    input(p.RequestV1, {
      type: "term.sub",
      rid: "sub",
      sid: v.sid,
      terminalId: v.terminalId,
      cols: v.cols,
      rows: v.rows,
    });
    const key = slotKey(v.connectionId, v.sid),
      id = v.terminalId;
    const existing = this.slots.get(key);
    const s = existing ?? this.slot(v, push);
    return this.exclusive(id, async () => {
      if (!s.active || s.deviceId !== v.deviceId || s.terminalId !== id)
        throw new BridgeError("STALE_WRITE");
      const old = this.leases.get(id);
      if (old) {
        if (v.takeover !== true || old.slot === s) {
          if (!existing && this.slots.get(key) === s) {
            s.active = false;
            this.slots.delete(key);
          }
          this.available(id);
        }
        old.frozen = true;
        old.slot.screens.freeze("takeover");
        await this.drop(old, true).catch(() => {});
      }
      if (!s.active) throw new BridgeError("STALE_WRITE");
      const token: string = randomUUID();
      let lease: Lease | undefined;
      try {
        const stream = this.client.openTerminalControl(
          id,
          v.cols,
          v.rows,
          v.takeover === true,
          (r) => {
            if (!s.active || !lease || lease.frozen) return;
            if (r.kind === "opened") {
              void this.detach(s);
              this.leases.set(id, lease);
              this.renew(lease);
              onGranted?.(token);
            }
            if (r.kind === "closed") {
              lease.frozen = true;
              s.screens.freeze("lost");
              void this.release(s.connectionId, s.sid).catch(() => {});
              return;
            }
            s.screens.add(r);
          },
        );
        s.opening = stream;
        lease = {
          slot: s,
          token,
          stream,
          next: 1n,
          items: 0,
          bytes: 0,
          tail: Promise.resolve(),
          frozen: false,
        };
        await stream.ready;
        if (!s.active || lease.frozen) throw new BridgeError("STALE_WRITE");
        return token;
      } catch (e) {
        if (!this.leases.has(id)) await this.restore(s);
        throw e;
      } finally {
        s.opening = undefined;
      }
    });
  }
  private renew(l: Lease) {
    clearTimeout(l.timer);
    l.timer = setTimeout(() => {
      void this.release(l.slot.connectionId, l.slot.sid).catch(() => {});
    }, p.HEARTBEAT_TIMEOUT_MS);
  }
  heartbeat(connectionId: string) {
    for (const l of this.leases.values())
      if (l.slot.connectionId === connectionId && !l.frozen) this.renew(l);
  }
  private async drop(l: Lease, restore: boolean, onReleased?: () => void) {
    l.frozen = true;
    clearTimeout(l.timer);
    try {
      await l.stream.release();
      onReleased?.();
    } finally {
      this.leases.delete(l.slot.terminalId);
      if (restore && l.slot.active) await this.restore(l.slot);
    }
  }
  release(connectionId: string, sid: string, onReleased?: () => void) {
    const s = this.slots.get(slotKey(connectionId, sid));
    if (!s) return Promise.reject(new BridgeError("STALE_WRITE"));
    const l = this.leases.get(s.terminalId);
    if (!l || l.slot !== s)
      return Promise.reject(new BridgeError("STALE_WRITE"));
    l.frozen = true;
    return this.exclusive(s.terminalId, async () => {
      if (this.leases.get(s.terminalId) !== l)
        throw new BridgeError("STALE_WRITE");
      await this.drop(l, true, onReleased);
    });
  }
  async unsubscribe(connectionId: string, sid: string) {
    const key = slotKey(connectionId, sid),
      s = this.slots.get(key);
    if (!s) return;
    s.active = false;
    this.slots.delete(key);
    s.screens.clear();
    const l = this.leases.get(s.terminalId);
    if (l?.slot === s) l.frozen = true;
    const opening = s.opening;
    await Promise.all([
      this.detach(s),
      opening && opening !== l?.stream ? opening.stop() : undefined,
      this.exclusive(s.terminalId, async () => {
        const current = this.leases.get(s.terminalId);
        if (current?.slot === s) await this.drop(current, false);
      }),
    ]);
  }
  async disconnect(connectionId: string) {
    await Promise.allSettled(
      [...this.slots.values()]
        .filter((s) => s.connectionId === connectionId)
        .map((s) => this.unsubscribe(connectionId, s.sid)),
    );
  }
  async shutdown() {
    await Promise.all(
      [...new Set([...this.slots.values()].map((s) => s.connectionId))].map(
        (id) => this.disconnect(id),
      ),
    );
  }
  async write(connectionId: string, r: Write) {
    const s = this.slots.get(slotKey(connectionId, r.sid)),
      l = s && this.leases.get(s.terminalId);
    if (
      !l ||
      l.slot !== s ||
      l.frozen ||
      l.token !== r.lease ||
      String(l.next) !== r.n
    )
      throw new BridgeError("STALE_WRITE");
    input(p.RequestV1, r);
    const size =
      r.type === "term.input"
        ? Buffer.byteLength(r.text)
        : r.type === "term.key"
          ? p.KEY_BYTES[r.key].length
          : 0;
    if (
      l.items >= p.MAX_INPUT_QUEUE_ITEMS ||
      l.bytes + size > p.MAX_INPUT_QUEUE_BYTES
    )
      throw new BridgeError("RATE_LIMITED");
    l.next++;
    l.items++;
    l.bytes += size;
    const run = l.tail
      .then(async () => {
        if (l.frozen) throw new BridgeError("STALE_WRITE");
        try {
          switch (r.type) {
            case "term.input":
              return await l.stream.writeInputText(r.text);
            case "term.key":
              return await l.stream.writeInputBytes(p.KEY_BASE64[r.key]);
            case "term.resize":
              return await l.stream.resize(r.cols, r.rows);
            case "term.scroll":
              return await l.stream.scroll(r.direction, r.lines);
          }
        } catch (e) {
          if (e instanceof BridgeError && e.delivery !== "none" && !l.frozen) {
            l.frozen = true;
            s.screens.freeze("unknown");
            void this.release(connectionId, r.sid).catch(() => {});
          }
          throw e;
        }
      })
      .finally(() => {
        l.items--;
        l.bytes -= size;
      });
    l.tail = run.then(
      () => {},
      () => {},
    );
    return run;
  }
  guardedAgentSend(terminalId: string, text: string, check?: () => void) {
    return this.exclusive(terminalId, async () => {
      this.available(terminalId);
      check?.();
      return this.client.sendAgent(terminalId, text);
    });
  }
  guardedAgentSendKeys(
    terminalId: string,
    request: p.SendKeysRequest,
    check?: () => void,
  ) {
    return this.exclusive(terminalId, async () => {
      this.available(terminalId);
      const req = input(p.SendKeysRequest, request);
      const a = await this.client.getAgent(terminalId);
      if (
        a.sequence === null ||
        a.status !== req.expectedStatus ||
        a.sequence !== req.expectedSequence
      )
        throw new BridgeError("CONFLICT");
      check?.();
      return this.client.sendAgentKeys(terminalId, req.keys);
    });
  }
}
