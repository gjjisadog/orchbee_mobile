import { EventEmitter } from "node:events";
import { PassThrough } from "node:stream";
import { readFileSync } from "node:fs";
import type { ChildProcessWithoutNullStreams } from "node:child_process";
import { Runner, OrchbeeClient } from "../src/index.js";
function fixtures(name: string) {
  return readFileSync(
    new URL(
      import.meta.resolve(
        "@orchbee-mobile/protocol/fixtures/upstream-" + name + ".v1.jsonl",
      ),
    ),
    "utf8",
  )
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
}
export const [opened, event, batch, gap, lost] = fixtures("events");
export const [control, frame, reply, history, reset, closed] =
  fixtures("terminal");
export const observe = {
  ...control,
  result: { width: 120, height: 40, mode: "observe" },
};
export const id = (i: number) => i.toString(16).padStart(32, "0");
export const tid = id(10),
  sessionId = id(1);
export class Child extends EventEmitter {
  stdin = new PassThrough();
  stdout = new PassThrough();
  stderr = new PassThrough();
  signals: string[] = [];
  input = "";
  done = false;
  ignoreTerm = false;
  constructor(
    readonly args: string[],
    readonly env: NodeJS.ProcessEnv,
  ) {
    super();
    this.stdin.on("data", (b) => (this.input += b.toString()));
  }
  send(record: unknown) {
    this.stdout.write(JSON.stringify(record) + "\n");
  }
  finish(code = 0) {
    if (this.done) return;
    this.done = true;
    this.stdout.end();
    this.stderr.end();
    setImmediate(() => this.emit("close", code));
  }
  kill(signal: string) {
    this.signals.push(signal);
    if (signal !== "SIGTERM" || !this.ignoreTerm) this.finish(1);
    return true;
  }
}
export function mock(handler: (c: Child) => void) {
  const children: Child[] = [];
  const runner = new Runner(
    "/bin/orchbee",
    "test",
    (_, args, opts) => {
      if (opts.shell !== false) throw Error();
      const c = new Child(args, opts.env!);
      children.push(c);
      queueMicrotask(() => handler(c));
      return c as unknown as ChildProcessWithoutNullStreams;
    },
    10,
  );
  return { runner, children, client: new OrchbeeClient(runner, ["codex"]) };
}
export const tick = () => new Promise<void>((ok) => setImmediate(ok));
export const place = {
  workspaceId: id(3),
  terminalContextId: id(5),
  panelId: id(30),
  tabId: id(4),
  terminalId: tid,
  presentationId: id(20),
};
const presentation = (i: number) => ({
  presentationId: id(i + 20),
  label: "Shell",
  customLabel: null,
  binding: { terminalId: id(i + 10), workerId: id(42) },
});
const file = {
  kind: "panel",
  panelId: id(31),
  content: { kind: "file", machine: "local", label: "File", contentId: id(32) },
};
const panel = {
  kind: "panel",
  panelId: id(30),
  primaryPresentation: presentation(0),
  childPresentations: [presentation(1), presentation(2)],
};
const split = (a: unknown, b: unknown) => ({
  kind: "split",
  orientation: "horizontal",
  splitId: id(35),
  children: [a, b].map((node) => ({ node, slotId: id(36) })),
});
export const source = { kind: "workbench-snapshot", sessionId, revision: "36" };
export const snapshot = {
  schema: "orchbee.api.snapshot",
  version: 1,
  source,
  result: {
    snapshot: {
      kind: "workbench.snapshot",
      protocolVersion: 1,
      sessionId,
      revision: "36",
      navigation: {
        projects: [],
        directories: [],
        workspaceOrder: [id(3)],
        workspaces: [
          {
            workspaceId: id(3),
            terminalContextId: id(5),
            projectId: null,
            primaryDirectoryId: null,
            label: "/private/path",
          },
        ],
      },
      terminalContexts: [
        {
          terminalContextId: id(5),
          groups: [],
          tabs: [
            {
              tabId: id(4),
              label: "Tab",
              groupId: null,
              pinned: false,
              root: split(file, split(panel, { ...file, panelId: id(33) })),
            },
          ],
        },
      ],
    },
  },
};
export const agent = {
  provider: "codex",
  status: "blocked",
  source: "terminal",
  ordinal: 1,
  name: "Agent",
  placement: place,
  terminal: {
    sequence: "9007199254740993",
    state: "blocked",
    provider: "codex",
  },
};
const agentSource = { kind: "agent-read", requestId: id(7) };
export const page = {
  schema: "orchbee.agent.list",
  version: 1,
  source: agentSource,
  result: {
    kind: "listed",
    clientId: null,
    revision: 1,
    nextCursor: null,
    items: [agent],
  },
};
export const get = {
  schema: "orchbee.agent.get",
  version: 1,
  source: agentSource,
  result: {
    kind: "projected",
    agent,
    detection: { secret: true },
    inspection: { secret: true },
    explanation: null,
  },
};
