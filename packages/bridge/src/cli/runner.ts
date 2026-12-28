import {
  spawn,
  type ChildProcessWithoutNullStreams,
  type SpawnOptionsWithoutStdio,
} from "node:child_process";
import { isAbsolute } from "node:path";
import { BridgeError } from "../error.js";
import { Ndjson } from "./ndjson.js";

export type ProcessFactory = (
  path: string,
  args: string[],
  options: SpawnOptionsWithoutStdio,
) => ChildProcessWithoutNullStreams;
export interface Running {
  write(data: string): void;
  end(data?: string): void;
  done: Promise<number | null>;
  stop(): Promise<void>;
}
export class Runner {
  private live = new Set<Running>();
  private stopped = false;
  constructor(
    private path: string,
    private sessionName: string,
    private factory: ProcessFactory = spawn,
    private graceMs = 2000,
  ) {
    if (!isAbsolute(path) || !sessionName || /^[-]|\0/.test(sessionName))
      throw new BridgeError("BAD_REQUEST");
  }
  run(
    args: string[],
    onRecord: (value: unknown) => void,
    timeoutMs = 0,
    format: "json" | "ndjson" = "ndjson",
  ): Running {
    if (args.some((arg) => /^--session(?:=|$)/.test(arg)))
      throw new BridgeError("BAD_REQUEST");
    if (this.stopped) throw new BridgeError("UPSTREAM_UNAVAILABLE");
    const env = Object.fromEntries(
      Object.entries(process.env).filter(([k]) => !k.startsWith("ORCHBEE_")),
    );
    let child: ChildProcessWithoutNullStreams;
    try {
      child = this.factory(
        this.path,
        ["--session", this.sessionName, ...args, "--format", "json"],
        { env, shell: false },
      );
    } catch {
      throw new BridgeError("UPSTREAM_UNAVAILABLE");
    }
    let failure: BridgeError | undefined,
      kill: NodeJS.Timeout | undefined,
      closed = false;
    const parser = new Ndjson(onRecord, format);
    const terminate = () => {
      if (closed || kill) return;
      kill = setTimeout(() => child.kill("SIGKILL"), this.graceMs);
      child.kill("SIGTERM");
    };
    const fail = (err: unknown) => {
      failure ??=
        err instanceof BridgeError
          ? err
          : new BridgeError("UPSTREAM_UNAVAILABLE");
      terminate();
    };
    const timer = timeoutMs
      ? setTimeout(() => fail(new BridgeError("UPSTREAM_TIMEOUT")), timeoutMs)
      : undefined;
    const done = new Promise<number | null>((resolve, reject) => {
      child.once("close", (code) => {
        closed = true;
        clearTimeout(timer);
        clearTimeout(kill);
        this.live.delete(proc);
        if (failure) reject(failure);
        else resolve(code);
      });
    });
    // Keep diagnostics local, even on non-zero exit.
    let stderr = Buffer.alloc(0);
    child.stderr.on("data", (chunk: Buffer) => {
      if (stderr.length < 4096)
        stderr = Buffer.concat([
          stderr,
          chunk.subarray(0, 4096 - stderr.length),
        ]);
    });
    child.stdout.on("data", (chunk: Buffer) => {
      if (!failure)
        try {
          parser.push(chunk);
        } catch (e) {
          fail(e);
        }
    });
    child.stdout.on("end", () => {
      if (failure) return;
      try {
        parser.end();
      } catch (e) {
        fail(e);
      }
    });
    for (const stream of [child.stdin, child.stdout, child.stderr, child])
      stream.on("error", fail);
    const proc: Running = {
      write: (data) => {
        child.stdin.write(data);
      },
      end: (data) => {
        child.stdin.end(data);
      },
      done,
      stop: async () => {
        terminate();
        await done.catch(() => {});
      },
    };
    this.live.add(proc);
    return proc;
  }
  async shutdown() {
    this.stopped = true;
    await Promise.all([...this.live].map((p) => p.stop()));
  }
}
