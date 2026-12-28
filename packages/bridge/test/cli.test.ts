import { it, expect, vi } from "vitest";
import { MAX_UPSTREAM_LINE_BYTES } from "@orchbee-mobile/protocol";
import { Ndjson, Runner, projectSnapshot } from "../src/index.js";
import {
  agent,
  get,
  id,
  mock,
  opened,
  page,
  place,
  sessionId,
  snapshot,
  source,
  tid,
} from "./mock.js";
it("decodes every byte boundary, CRLF and coalesced records", () => {
  const list: unknown[] = [];
  const d = new Ndjson((x) => list.push(x));
  for (const b of Buffer.from('{"x":"你好🐝"}\r\n')) d.push(Buffer.from([b]));
  d.push(Buffer.from("1\n2\n"));
  d.end();
  expect(list).toEqual([{ x: "你好🐝" }, 1, 2]);
});
it("rejects invalid UTF8, unfinished EOF and overlong records", () => {
  const d = new Ndjson(() => {});
  expect(() => d.push(Buffer.alloc(MAX_UPSTREAM_LINE_BYTES + 1, 65))).toThrow(
    "PAYLOAD_TOO_LARGE",
  );
  expect(() => d.push(Buffer.from([255, 10]))).toThrow("PROTOCOL_ERROR");
  d.push(Buffer.from('{"x":'));
  expect(() => d.end()).toThrow("PROTOCOL_ERROR");
});
it("pins session and shell, strips routing, drains stderr and escalates", async () => {
  expect(() => new Runner("orchbee", "a")).toThrow();
  vi.stubEnv("ORCHBEE_RUN_TOKEN", "secret");
  vi.stubEnv("ORCHBEE_TERMINAL_ID", tid);
  const { runner, children } = mock(() => {});
  const proc = runner.run(["api", "snapshot"], () => {});
  vi.unstubAllEnvs();
  const c = children[0]!;
  c.ignoreTerm = true;
  c.stderr.write(Buffer.alloc(1000000));
  expect(Object.keys(c.env).some((k) => k.startsWith("ORCHBEE_"))).toBe(false);
  expect(c.args).toEqual([
    "--session",
    "test",
    "api",
    "snapshot",
    "--format",
    "json",
  ]);
  await runner.shutdown();
  await proc.done;
  expect(c.signals).toEqual(["SIGTERM", "SIGKILL"]);
});
it("paginates and joins exact placements across recursive splits", async () => {
  const { client } = mock((c) => {
    c.send(
      c.args.includes("snapshot")
        ? snapshot
        : c.args.includes("--cursor")
          ? {
              ...page,
              result: {
                ...page.result,
                items: [
                  {
                    ...agent,
                    terminal: null,
                    placement: {
                      ...place,
                      presentationId: id(21),
                      terminalId: id(11),
                    },
                  },
                  { ...agent, placement: { ...place, tabId: id(99) } },
                ],
              },
            }
          : { ...page, result: { ...page.result, nextCursor: "u1.abc" } },
    );
    c.finish();
  });
  const s = projectSnapshot(
    await client.getSnapshot(),
    await client.listAgents(),
    opened.result.outcome.cursor,
  );
  expect(s.agents.map((a) => a.sequence)).toEqual(["9007199254740993", null]);
  expect(s.workspaces[0]).toMatchObject({
    label: "Workspace 1",
    tabs: [
      {
        root: {
          children: [
            { terminals: [] },
            {
              children: [
                { terminals: [10, 11, 12].map((i) => ({ terminalId: id(i) })) },
                { terminals: [] },
              ],
            },
          ],
        },
      },
    ],
  });
  expect(
    (
      await client.closePreview({ collection: "panels", id: id(30) })
    ).targets.map((t) => t.id),
  ).toEqual([30, 10, 11, 12].map(id));
});
it("whitelists get, clips read at a complete UTF8 boundary", async () => {
  const { client } = mock((c) => {
    c.send(
      c.args.includes("get")
        ? get
        : {
            schema: "orchbee.terminal.output",
            version: 1,
            source,
            result: {
              content: {
                text: "x".repeat(65535) + "🐝",
                firstRow: null,
                lastRow: null,
                physicalRows: 1,
                startsMidLine: false,
                endsMidLine: false,
              },
              cursor: null,
              encoding: "text",
              selection: { lines: 40, source: "recent" },
              observed: {
                alternateScreen: false,
                capacityOmittedRows: "0",
                columns: 80,
                generation: "1",
                revision: "1",
                screenRows: 24,
                totalRows: "1",
                windowRows: 1,
                windowStart: "0",
              },
              terminal: { terminalId: tid, workerId: id(42), boundTo: place },
            },
          },
    );
    c.finish();
  });
  expect(Object.keys(await client.getAgent(tid)).sort()).toEqual([
    "name",
    "panelId",
    "presentationId",
    "provider",
    "sequence",
    "status",
    "terminalId",
  ]);
  expect(await client.readAgent(tid)).toEqual({
    text: "x".repeat(65535),
    truncated: true,
  });
});
const sendSource = {
  kind: "terminal.send",
  sessionId,
  requestId: id(2),
  snapshotRevision: "1",
};
export const receipt = {
  schema: "orchbee.terminal.send",
  version: 1,
  source: sendSource,
  result: {
    action: "terminal.send",
    sessionId,
    requestId: id(2),
    workerId: id(42),
    terminalId: tid,
    inputStatus: "accepted",
    cleanupStatus: "confirmed",
    payloadKind: "key",
    records: 1,
    recordsAccepted: 1,
    firstStoppedRecord: 0,
    acceptedEncodedBytes: 1,
    target: { hostEpoch: id(8), hostTerminalId: tid, workerGeneration: "1" },
  },
};
it("keeps send text off argv, validates nested submission and allowlist", async () => {
  const { client, children } = mock((c) => {
    c.send(
      c.args.includes("start")
        ? {
            schema: "orchbee.agent.start",
            version: 1,
            result: {
              kind: "started",
              confirmation: "launched",
              providerId: "codex",
              elapsedMs: 0,
              submission: null,
              interactiveReady: false,
              place: "new-tab",
              panelId: id(31),
            },
          }
        : c.args.includes("send")
          ? {
              schema: "orchbee.agent.send",
              version: 1,
              source: sendSource,
              result: {
                kind: "sent",
                agent: {
                  terminalId: tid,
                  provider: "codex",
                  handle: "a",
                  name: null,
                },
                sender: { kind: "none" },
                state: "working",
                submission: receipt,
              },
            }
          : receipt,
    );
    c.finish();
  });
  await expect(
    client.startAgent({ program: "sh", panelId: id(30) }),
  ).rejects.toThrow("FORBIDDEN");
  await client.startAgent({ program: "codex", panelId: id(30) });
  expect(children[0]?.args.slice(2)).toEqual([
    "agent",
    "start",
    "codex",
    "--new-tab",
    "--panel",
    id(30),
    "--no-focus",
    "--format",
    "json",
  ]);
  expect(await client.sendAgent(tid, "--secret")).toEqual({
    state: "working",
    inputStatus: "accepted",
  });
  expect(children[1]?.input).toBe("--secret");
  expect(children[1]?.args).not.toContain("--secret");
  expect(await client.sendAgentKeys(tid, ["enter"])).toEqual({
    inputStatus: "accepted",
    recordsAccepted: 1,
    cleanupStatus: "confirmed",
  });
});
it.each([
  [{ ...receipt, version: 2 }, 0, "unknown"],
  [receipt, 7, "accepted"],
  [
    { schema: "orchbee.cli.failure", version: 1, failure: { kind: "denied" } },
    1,
    "none",
  ],
  [
    {
      schema: "orchbee.cli.failure.agent-send",
      version: 1,
      failure: {
        kind: "rejected",
        details: {
          submission: {
            ...receipt,
            result: {
              ...receipt.result,
              records: 2,
              inputStatus: "partial-accepted",
              reason: "host-rejected",
            },
          },
        },
      },
    },
    1,
    "partial",
  ],
] as const)("maps write failure %#", async (data, code, delivery) => {
  const { client } = mock((c) => {
    c.send(data);
    c.finish(code);
  });
  await expect(client.sendAgentKeys(tid, ["tab"])).rejects.toMatchObject({
    delivery,
  });
});
it("accepts one pretty-printed JSON document and rejects trailing documents", async () => {
  const { client, children } = mock((c) => {
    c.stdout.write(JSON.stringify(snapshot, null, 2) + "\n");
    if (children.length === 2) c.send(snapshot);
    c.finish();
  });
  expect((await client.getSnapshot()).revision).toBe("36");
  await expect(client.getSnapshot()).rejects.toThrow("PROTOCOL_ERROR");
});
it("uses distinct workspace and tab dry-run schemas and never forwards observation details", async () => {
  const { client, children } = mock((c) => {
    const workspace = c.args.includes("workspace");
    const terminals = [
      { terminalId: tid, boundTo: place, observation: { cwd: "secret" } },
    ];
    c.send({
      version: 1,
      source,
      schema: workspace
        ? "orchbee.workspace.close-preview"
        : "orchbee.terminal.list",
      result: workspace
        ? { workspace: { workspaceId: id(3), label: "/secret" }, terminals }
        : { terminals },
    });
    c.finish();
  });
  for (const [collection, target] of [
    ["workspaces", id(3)],
    ["tabs", id(4)],
  ] as const) {
    const result = await client.closePreview({ collection, id: target });
    expect(result.targets.map((t) => t.id)).toEqual([target, tid]);
    expect(JSON.stringify(result)).not.toContain("secret");
  }
  expect(
    children.every(
      (c) => c.args.includes("--dry-run") && !c.args.includes("--confirm"),
    ),
  ).toBe(true);
});
it("creates without focus, projects new IDs and distinguishes accepted close", async () => {
  const envelope = (schema: string, result: unknown) => ({
    schema: "orchbee." + schema,
    version: 1,
    result,
  });
  const { client, children } = mock((c) => {
    const [kind, verb] = c.args.slice(2);
    const action = kind + "." + verb;
    if (verb === "close")
      c.send(
        envelope("mutation.result", {
          action,
          outcome: "accepted",
          closeRequestId: id(77),
        }),
      );
    else if (kind === "workspace")
      c.send(
        envelope("workspace.creation", {
          outcome: "completed",
          workspace: envelope("mutation.result", {
            action,
            outcome: "committed",
            workspaceId: id(3),
          }),
        }),
      );
    else
      c.send(
        envelope("creation.result", {
          action,
          outcome: "committed",
          tabId: id(4),
          revision: "9",
          panelId: id(30),
          newPanelId: id(31),
          postCreate: { outcome: "not-requested" },
        }),
      );
    c.finish();
  });
  await expect(client.createWorkspace({ label: "--exec" })).rejects.toThrow(
    "BAD_REQUEST",
  );
  expect(await client.createWorkspace({ label: "A" })).toEqual({
    workspaceId: id(3),
  });
  expect(await client.createTab({ workspaceId: id(3), label: "B" })).toEqual({
    tabId: id(4),
  });
  expect(
    await client.splitPanel({ panelId: id(30), direction: "right" }),
  ).toEqual({ panelId: id(31) });
  expect(children.every((c) => c.args.includes("--no-focus"))).toBe(true);
  expect(await client.closeResource({ collection: "tabs", id: id(4) })).toEqual(
    { state: "pending", operationId: id(77) },
  );
  expect(children.at(-1)?.args).toContain("--confirm");
});
it("rejects cursor loops and never exposes invalid output or stderr", async () => {
  const { client, children } = mock((c) => {
    c.stderr.write("/private/secret");
    c.send({ ...page, result: { ...page.result, nextCursor: "u1.repeat" } });
    c.finish();
  });
  await expect(client.listAgents()).rejects.toMatchObject({
    message: "PROTOCOL_ERROR",
  });
  expect(children.length).toBe(2);
});
