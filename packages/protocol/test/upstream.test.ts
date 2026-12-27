import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import * as p from "../src/index.js";

for (const [file, schema, kinds] of [
  ["events", p.UpstreamEventsV1, ["opened", "event", "event", "gap", "closed"]],
  [
    "terminal",
    p.UpstreamTerminalV1,
    ["opened", "frame", "control", "history", "reset", "closed"],
  ],
] as const) {
  const rows = readFileSync(
    new URL("../fixtures/upstream-" + file + ".v1.jsonl", import.meta.url),
    "utf8",
  )
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
  it("reads " + file + " JSONL in order and rejects other versions", () => {
    const parsed = rows.map((row) => schema.parse(row));
    expect(parsed.map((x) => x.kind)).toEqual(kinds);
    expect(JSON.stringify(parsed)).not.toContain("matchedLine");
    for (const row of rows)
      expect(schema.safeParse({ ...row, version: 2 }).success).toBe(false);
  });
}
it("validates control operations and mutually exclusive encodings", () => {
  const input = { type: "terminal.input" };
  for (const value of [
    { ...input, text: "hello" },
    { ...input, bytes: "Gw==" },
    { type: "terminal.resize", cols: 80, rows: 24 },
    { type: "terminal.scroll", direction: "up", source: "wheel", lines: 65535 },
    { type: "terminal.release" },
  ])
    expect(p.UpstreamControlInputV1.parse(value)).toEqual(value);
  for (const value of [
    input,
    { ...input, text: "a", bytes: "YQ==" },
    { ...input, bytes: "abc!" },
    { ...input, text: "a".repeat(262145) },
    { type: "terminal.key", key: "enter" },
    { type: "terminal.release", terminate: true },
  ])
    expect(p.UpstreamControlInputV1.safeParse(value).success).toBe(false);
});
const id = "a".repeat(32),
  source = { kind: "workbench-snapshot", sessionId: id, revision: "1" };
const cli = (schema: string, result: unknown) => ({
  schema: "orchbee." + schema,
  version: 1,
  result,
  source,
});
const boundTo = {
  panelId: id,
  presentationId: id,
  terminalContextId: id,
  tabId: id,
};
it("accepts a split containing a file and unbound presentation", () => {
  const file = {
    kind: "panel",
    panelId: id,
    content: { kind: "file", contentId: id, label: "File", machine: "local" },
  };
  const pane = {
    kind: "panel",
    panelId: id,
    primaryPresentation: {
      presentationId: id,
      label: "Shell",
      binding: null,
      customLabel: null,
    },
    childPresentations: [],
  };
  const root = {
    kind: "split",
    orientation: "horizontal",
    splitId: id,
    children: [file, pane].map((node) => ({ node, slotId: id })),
  };
  const snapshot = {
    kind: "workbench.snapshot",
    sessionId: id,
    protocolVersion: 1,
    revision: "1",
    navigation: {
      directories: [],
      projects: [],
      workspaces: [],
      workspaceOrder: [],
    },
    terminalContexts: [
      {
        terminalContextId: id,
        groups: [],
        tabs: [{ tabId: id, label: "tab", pinned: false, groupId: null, root }],
      },
    ],
  };
  expect(
    p.UpstreamSnapshotV1.parse(cli("api.snapshot", { snapshot })).result
      .snapshot,
  ).toEqual(snapshot);
});
const agentSource = {
  kind: "agent-projection",
  canonicalRevision: 1,
  reportRevision: "1",
  sessionId: id,
  workbenchRevision: "1",
};
const agent = {
  provider: "sample",
  source: "terminal",
  status: "blocked",
  placement: { ...boundTo, workspaceId: id, terminalId: id },
  terminal: {
    provider: "sample",
    sequence: "9007199254740993",
    state: "blocked",
  },
};
it("distinguishes numeric list revisions and nullable pagination", () => {
  const list = { ...cli("agent.list", {}), source: agentSource };
  for (const page of [
    { items: [], nextCursor: null },
    { items: [{ ...agent, ordinal: 1 }], nextCursor: "u1.YQ" },
  ]) {
    const result = { kind: "listed", clientId: null, revision: 1, ...page };
    expect(p.UpstreamAgentListV1.parse({ ...list, result }).result).toEqual(
      result,
    );
    expect(
      p.UpstreamAgentListV1.safeParse({
        ...list,
        result: { ...result, revision: "1" },
      }).success,
    ).toBe(false);
  }
});
it("omits agent evidence and inspection from the projection", () => {
  const result = {
    kind: "projected",
    agent,
    detection: null,
    explanation: null,
    inspection: { private: true },
  };
  expect(
    p.UpstreamAgentGetV1.parse({
      ...cli("agent.get", result),
      source: agentSource,
    }).result,
  ).toEqual({ kind: "projected", agent });
});
it("keeps row boundaries inside content", () => {
  const content = {
    text: "sample",
    firstRow: "1",
    lastRow: "1",
    physicalRows: 1,
    startsMidLine: false,
    endsMidLine: false,
  };
  const result = {
    content,
    cursor: null,
    encoding: "text",
    observed: {
      alternateScreen: false,
      capacityOmittedRows: "0",
      columns: 80,
      generation: "1",
      revision: "1",
      screenRows: 24,
      totalRows: "24",
      windowRows: 24,
      windowStart: "0",
    },
    selection: { lines: 1, source: "recent" },
    terminal: { terminalId: id, workerId: id, boundTo },
  };
  expect(
    p.UpstreamTerminalOutputV1.parse(cli("terminal.output", result)).result
      .content,
  ).toEqual(content);
});
const sendSource = {
  kind: "terminal.send",
  requestId: id,
  sessionId: id,
  snapshotRevision: "3",
};
const submission = {
  ...cli("terminal.send", {
    action: "terminal.send",
    requestId: id,
    sessionId: id,
    workerId: id,
    terminalId: id,
    inputStatus: "partial-accepted",
    cleanupStatus: "unconfirmed",
    payloadKind: "sequence",
    records: 2,
    recordsAccepted: 1,
    firstStoppedRecord: 2,
    acceptedEncodedBytes: 1,
    reason: "host-rejected",
    target: { hostEpoch: id, hostTerminalId: id, workerGeneration: "1" },
  }),
  source: sendSource,
};
it("keeps partial delivery in the nested receipt", () => {
  const result = {
    kind: "sent",
    agent: { terminalId: id, handle: "sample", name: null, provider: "sample" },
    sender: { kind: "none" },
    state: "blocked",
    submission,
  };
  const parsed = p.UpstreamAgentSendV1.parse({
    ...cli("agent.send", result),
    source: sendSource,
  });
  expect(parsed.result.submission.result.inputStatus).toBe("partial-accepted");
  expect(
    p.UpstreamTerminalSendV1.safeParse({ ...submission, version: 2 }).success,
  ).toBe(false);
});
it("requires a child terminal and permits a launch without submission", () => {
  const result = {
    kind: "started",
    confirmation: "launched",
    providerId: "sample",
    elapsedMs: 1,
    submission: null,
    interactiveReady: false,
    place: "child",
    panelId: id,
  };
  const start = { schema: "orchbee.agent.start", version: 1, result };
  expect(p.UpstreamAgentStartV1.safeParse(start).success).toBe(false);
  expect(
    p.UpstreamAgentStartV1.parse({
      ...start,
      result: { ...result, terminalId: id },
    }).result.submission,
  ).toBeNull();
});
it("recognizes CLI failures only for known schemas", () => {
  const failure = { kind: "timeout", details: { stage: "events" } };
  for (const schema of ["orchbee.cli.failure", "orchbee.cli.failure.events"])
    expect(
      p.UpstreamFailureV1.parse({ schema, version: 1, failure }).failure.kind,
    ).toBe("timeout");
  expect(
    p.UpstreamFailureV1.safeParse({
      schema: "orchbee.cli.failure.future",
      version: 1,
      failure,
    }).success,
  ).toBe(false);
});
