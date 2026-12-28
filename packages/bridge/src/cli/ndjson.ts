import { MAX_UPSTREAM_LINE_BYTES as limit } from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";

export class Ndjson {
  private buf = Buffer.alloc(4096);
  private length = 0;
  private decoder = new TextDecoder("utf-8", { fatal: true });
  constructor(
    private emit: (record: unknown) => void,
    private format: "ndjson" | "json" = "ndjson",
  ) {}
  push(chunk: Buffer) {
    for (let start = 0; start < chunk.length;) {
      const lf = this.format === "json" ? -1 : chunk.indexOf(10, start),
        end = lf < 0 ? chunk.length : lf;
      const size = this.length + end - start;
      if (
        size > limit + 1 ||
        (size === limit + 1 &&
          (end > start ? chunk[end - 1] : this.buf[size - 1]) !== 13)
      )
        throw new BridgeError("PAYLOAD_TOO_LARGE");
      if (size > this.buf.length) {
        const next = Buffer.allocUnsafe(
          Math.min(limit + 1, Math.max(size, this.buf.length * 2)),
        );
        this.buf.copy(next, 0, 0, this.length);
        this.buf = next;
      }
      chunk.copy(this.buf, this.length, start, end);
      this.length = size;
      if (lf < 0) return;
      this.parse();
      start = end + 1;
    }
  }
  private parse() {
    let value: unknown;
    try {
      value = JSON.parse(
        this.decoder.decode(this.buf.subarray(0, this.length)),
      );
    } catch {
      throw new BridgeError("PROTOCOL_ERROR");
    }
    this.length = 0;
    this.emit(value);
  }
  end() {
    if (!this.length) return;
    if (this.format === "json") this.parse();
    else throw new BridgeError("PROTOCOL_ERROR");
  }
}
