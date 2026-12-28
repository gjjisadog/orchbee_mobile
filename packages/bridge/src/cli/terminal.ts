import {
  UpstreamTerminalV1,
  UpstreamControlInputV1,
  RequestV1,
} from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import type { Runner, Running } from "./runner.js";
import { id, input, upstream } from "./results.js";
type RecordV1 = UpstreamTerminalV1;
type Control = Extract<RecordV1, { kind: "control" }>["result"];
export type TerminalListener = (record: RecordV1) => void;
export class TerminalStream {
  private proc: Running;
  private ordinal = 0n;
  private pending?:
    | {
        operation: string;
        size: number;
        resolve: (n: number | undefined) => void;
        reject: (e: BridgeError) => void;
        timer: NodeJS.Timeout;
      }
    | undefined;
  private opened = false;
  private closed = false;
  private releasing?: Promise<void>;
  private confirmed = false;
  private timer: NodeJS.Timeout;
  private resolve!: () => void;
  private reject!: (e: BridgeError) => void;
  readonly ready = new Promise<void>((ok, fail) => {
    this.resolve = ok;
    this.reject = fail;
  });
  constructor(
    runner: Runner,
    terminalId: string,
    cols: number,
    rows: number,
    private mode: "observe" | "control",
    takeover: boolean,
    private emit: TerminalListener,
  ) {
    input(RequestV1, {
      type: "term.sub",
      rid: "r",
      sid: "s",
      terminalId,
      cols,
      rows,
    });
    this.proc = runner.run(
      [
        "terminal",
        "session",
        mode,
        input(id, terminalId),
        "--cols",
        String(cols),
        "--rows",
        String(rows),
        ...(takeover === true ? ["--takeover"] : []),
      ],
      (raw) => {
        const r = upstream(UpstreamTerminalV1, raw);
        if (this.closed) throw new BridgeError("PROTOCOL_ERROR");
        if (r.kind === "opened") {
          if (
            this.opened ||
            r.source.terminalId !== terminalId ||
            r.result.mode !== mode
          )
            throw new BridgeError("PROTOCOL_ERROR");
          this.opened = true;
          clearTimeout(this.timer);
          this.resolve();
        } else if (r.kind === "closed") {
          this.confirmed =
            r.result.cleanup !== "not-attached" &&
            ["released", "stdin-eof"].includes(r.result.reason);
          this.finish(
            new BridgeError(
              r.result.reason === "rejected" ? "BUSY" : "UPSTREAM_UNAVAILABLE",
            ),
            r,
          );
          return;
        } else if (r.kind === "control") {
          if (r.result.operation === "acquire") {
            if (!this.opened) throw new BridgeError("BUSY");
            return;
          }
          this.reply(r.result);
        } else if (!this.opened) throw new BridgeError("PROTOCOL_ERROR");
        this.emit(r);
      },
    );
    this.timer = setTimeout(() => {
      this.finish(new BridgeError("UPSTREAM_TIMEOUT"));
      void this.proc.stop();
    }, 5000);
    this.proc.done.then(
      () => this.finish(new BridgeError("UPSTREAM_UNAVAILABLE")),
      (e) => this.finish(e),
    );
  }
  private finish(e: BridgeError, record?: RecordV1) {
    if (this.closed) return;
    this.closed = true;
    clearTimeout(this.timer);
    this.reject(e);
    if (this.pending) {
      clearTimeout(this.pending.timer);
      this.pending.reject(new BridgeError("UNKNOWN", "unknown"));
      this.pending = undefined;
    }
    if (this.opened)
      this.emit(
        record ?? {
          kind: "closed",
          schema: "orchbee.terminal.stream",
          version: 1,
          result: { cleanup: "not-attached", reason: "transport-loss" },
        },
      );
    if (record) {
      this.timer = setTimeout(() => void this.proc.stop(), 2000);
      void this.proc.done
        .finally(() => clearTimeout(this.timer))
        .catch(() => {});
    }
  }
  private reply({ ordinal, operation, outcome: o }: Control) {
    const p = this.pending;
    if (!p || operation !== p.operation || ordinal !== String(this.ordinal))
      throw new BridgeError("PROTOCOL_ERROR");
    clearTimeout(p.timer);
    this.pending = undefined;
    if (operation === "input" && o.kind === "input-accepted") {
      if (o.acceptedBytes === p.size) p.resolve(p.size);
      else if (o.acceptedBytes < p.size)
        p.reject(new BridgeError("PARTIAL", "partial", o.acceptedBytes));
      else p.reject(new BridgeError("UNKNOWN", "unknown"));
    } else if (
      (operation === "resize" && o.kind === "resized") ||
      (operation === "scroll" && o.kind === "scroll-accepted")
    )
      p.resolve(undefined);
    else if (o.kind === "rejected" || o.kind === "unavailable")
      p.reject(
        new BridgeError(
          o.kind === "rejected" ? "CONFLICT" : "UPSTREAM_UNAVAILABLE",
        ),
      );
    else
      p.reject(
        new BridgeError(
          "UNKNOWN",
          "unknown",
          o.kind === "failed" ? o.acceptedBytes : undefined,
        ),
      );
  }
  private async send(data: UpstreamControlInputV1, size = 0) {
    if (
      !this.opened ||
      this.closed ||
      this.releasing ||
      this.mode !== "control" ||
      this.pending
    )
      throw new BridgeError("STALE_WRITE");
    const line = JSON.stringify(input(UpstreamControlInputV1, data)) + "\n";
    this.ordinal++;
    return new Promise<number | undefined>((resolve, reject) => {
      this.pending = {
        operation: data.type.slice(9),
        size,
        resolve,
        reject,
        timer: setTimeout(() => {
          this.finish(new BridgeError("UNKNOWN", "unknown"));
          void this.proc.stop();
        }, 5000),
      };
      this.proc.write(line);
    });
  }
  writeInputText(text: string) {
    return this.send({ type: "terminal.input", text }, Buffer.byteLength(text));
  }
  writeInputBytes(bytes: string) {
    return this.send(
      { type: "terminal.input", bytes },
      Buffer.byteLength(bytes, "base64"),
    );
  }
  resize(cols: number, rows: number) {
    return this.send({ type: "terminal.resize", cols, rows });
  }
  scroll(direction: "up" | "down", lines: number) {
    return this.send({ type: "terminal.scroll", direction, lines });
  }
  stop() {
    return this.proc.stop();
  }
  release() {
    return (this.releasing ??= this.detach());
  }
  private async detach() {
    if (this.mode === "observe") return this.stop();
    if (!this.closed) this.proc.end('{"type":"terminal.release"}\n');
    const timer = setTimeout(() => void this.stop(), 2000);
    try {
      const code = await this.proc.done.catch(() => null);
      if (!this.confirmed || code !== 0)
        throw new BridgeError("CLEANUP_UNKNOWN", "unknown");
    } finally {
      clearTimeout(timer);
    }
  }
}
