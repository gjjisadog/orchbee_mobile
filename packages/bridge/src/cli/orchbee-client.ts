import * as p from "@orchbee-mobile/protocol";
import { z } from "zod";
import { BridgeError } from "../error.js";
import {
  findPanel,
  panelTerminals,
  projectAgent,
  safeLabel,
  type Row,
} from "../session/projector.js";
import { type Runner } from "./runner.js";
import { checkReceipt, id, input, upstream } from "./results.js";
import { TerminalStream, type TerminalListener } from "./terminal.js";

const envelope = <T extends z.ZodType>(schema: string, result: T) =>
  z.object({
    schema: z.literal("orchbee." + schema),
    version: z.literal(1),
    result,
  });
const creation = (action: string) =>
  envelope(
    "creation.result",
    z.object({
      action: z.literal(action),
      outcome: z.literal("committed"),
      revision: p.Dec,
      tabId: id,
      panelId: id,
      postCreate: z.object({ outcome: z.enum(["not-requested", "completed"]) }),
    }),
  );
const workspace = envelope(
  "workspace.creation",
  z.object({
    outcome: z.literal("completed"),
    workspace: envelope(
      "mutation.result",
      z.object({
        action: z.literal("workspace.create"),
        outcome: z.literal("committed"),
        workspaceId: id,
      }),
    ),
  }),
);
const previewSource = z.object({
  kind: z.literal("workbench-snapshot"),
  sessionId: id,
  revision: p.Dec,
});
const terminals = z.array(
  z.object({ terminalId: id, boundTo: z.object({ tabId: id }) }),
);
const workspacePreview = envelope(
  "workspace.close-preview",
  z.object({
    workspace: z.object({ workspaceId: id, label: z.string() }),
    terminals,
  }),
).extend({ source: previewSource });
const tabPreview = envelope("terminal.list", z.object({ terminals })).extend({
  source: previewSource,
});
const closeOperation = envelope(
  "operation.close",
  z.object({
    family: z.enum(["workspace", "tab", "panel"]),
    observation: z.object({
      operationId: id,
      outcome: z.object({
        kind: z.literal("available"),
        status: z.object({
          kind: z.enum([
            "closing",
            "closed",
            "cleanup-blocked",
            "outcome-unknown",
            "disposed-awaiting-publication",
          ]),
        }),
      }),
    }),
  }),
);
type Target = p.ClosePreviewResponse["data"]["targets"][number];
export class OrchbeeClient {
  constructor(
    private runner: Runner,
    private allowedPrograms: readonly string[] = [],
  ) {}
  private async one<T>(
    args: string[],
    schema: z.ZodType<T>,
    write = false,
    stdin?: string,
  ): Promise<T> {
    let data: unknown;
    const proc = this.runner.run(
      args,
      (value) => {
        if (data !== undefined) throw new BridgeError("PROTOCOL_ERROR");
        data = value;
      },
      45000,
      "json",
    );
    proc.end(stdin);
    const code = await proc.done.catch((e: BridgeError) => {
      throw new BridgeError(e.code, write ? "unknown" : "none");
    });
    if (data === undefined && code !== 0)
      throw new BridgeError(
        code === 7 ? "UPSTREAM_TIMEOUT" : "UPSTREAM_UNAVAILABLE",
        write ? "unknown" : "none",
      );
    const parsed = upstream(schema, data, write);
    if (code !== 0) {
      const send = p.UpstreamTerminalSendV1.safeParse(data),
        agent = p.UpstreamAgentSendV1.safeParse(data);
      const r = send.data?.result ?? agent.data?.result.submission.result;
      if (r) {
        checkReceipt(r);
        throw new BridgeError("UNKNOWN", "accepted");
      }
      throw new BridgeError(
        code === 7 ? "UPSTREAM_TIMEOUT" : "UPSTREAM_UNAVAILABLE",
        write ? "unknown" : "none",
      );
    }
    return parsed;
  }
  async getSnapshot() {
    const { source, result } = await this.one(
      ["api", "snapshot"],
      p.UpstreamSnapshotV1,
    );
    if (
      source.sessionId !== result.snapshot.sessionId ||
      source.revision !== result.snapshot.revision
    )
      throw new BridgeError("PROTOCOL_ERROR");
    return result.snapshot;
  }
  async listAgents(sessionId?: string) {
    const rows: Row[] = [],
      seen = new Set<string>();
    let cursor: string | null = null;
    do {
      const page: p.UpstreamAgentListV1 = await this.one(
        ["agent", "list", ...(cursor ? ["--cursor", cursor] : [])],
        p.UpstreamAgentListV1,
      );
      if (page.source.kind === "agent-projection") {
        sessionId ??= page.source.sessionId;
        if (sessionId !== page.source.sessionId)
          throw new BridgeError("UPSTREAM_UNAVAILABLE");
      }
      rows.push(...page.result.items);
      cursor = page.result.nextCursor;
      if (cursor) {
        if (seen.has(cursor)) throw new BridgeError("PROTOCOL_ERROR");
        seen.add(cursor);
      }
    } while (cursor);
    return rows;
  }
  async getAgent(terminalId: string) {
    const { result } = await this.one(
      ["agent", "get", "--terminal", input(id, terminalId)],
      p.UpstreamAgentGetV1,
    );
    const agent = projectAgent(result.agent);
    if (!agent || agent.terminalId !== terminalId)
      throw new BridgeError("NOT_FOUND");
    return agent;
  }
  async readAgent(terminalId: string, lines = 40) {
    const { result } = await this.one(
      [
        "agent",
        "read",
        "--terminal",
        input(id, terminalId),
        "--source",
        "recent",
        "--plain",
        "--lines",
        String(input(p.ReadAgentRequest, { lines }).lines),
      ],
      p.UpstreamTerminalOutputV1,
    );
    if (result.terminal.terminalId !== terminalId || result.encoding !== "text")
      throw new BridgeError("PROTOCOL_ERROR");
    const bytes = Buffer.from(result.content.text);
    let end = Math.min(bytes.length, 65536);
    while (end < bytes.length && (bytes[end]! & 192) === 128) end--;
    return {
      text: bytes.toString("utf8", 0, end),
      truncated: bytes.length > 65536,
    };
  }
  async startAgent(request: p.StartAgentRequest) {
    const { program, panelId, task } = input(p.StartAgentRequest, request);
    if (!this.allowedPrograms.includes(program))
      throw new BridgeError("FORBIDDEN");
    if (task && /^\s*-|\0/.test(task)) throw new BridgeError("BAD_REQUEST");
    const { result: r } = await this.one(
      [
        "agent",
        "start",
        program,
        "--new-tab",
        "--panel",
        input(id, panelId),
        "--no-focus",
        ...(task ? ["--task", task] : []),
      ],
      p.UpstreamAgentStartV1,
      true,
    );
    if (r.place !== "new-tab")
      throw new BridgeError("PROTOCOL_ERROR", "unknown");
    if (r.submission) checkReceipt(r.submission.result);
    return {
      panelId: r.panelId,
      confirmation: r.confirmation,
      interactiveReady: r.interactiveReady,
      ...(r.submission ? { terminalId: r.submission.result.terminalId } : {}),
    };
  }
  async sendAgent(terminalId: string, text: string) {
    const { result: r } = await this.one(
      ["agent", "send", "--terminal", input(id, terminalId), "--stdin"],
      p.UpstreamAgentSendV1,
      true,
      input(p.SendAgentRequest, { text }).text,
    );
    checkReceipt(r.submission.result, terminalId);
    return { state: r.state, inputStatus: r.submission.result.inputStatus };
  }
  async sendAgentKeys(terminalId: string, keys: p.SpecialKeyV1[]) {
    const { result } = await this.one(
      [
        "agent",
        "send-keys",
        "--terminal",
        input(id, terminalId),
        ...input(p.SendKeysRequest.shape.keys, keys),
      ],
      p.UpstreamTerminalSendV1,
      true,
    );
    checkReceipt(result, terminalId);
    const { inputStatus, recordsAccepted, cleanupStatus } = result;
    return { inputStatus, recordsAccepted, cleanupStatus };
  }
  async createWorkspace(req: p.CreateWorkspaceRequest) {
    const { result } = await this.one(
      [
        "workspace",
        "create",
        "--label",
        input(p.CreateWorkspaceRequest, req).label,
        "--no-focus",
      ],
      workspace,
      true,
    );
    return { workspaceId: result.workspace.result.workspaceId };
  }
  async createTab(req: p.CreateTabRequest) {
    const { workspaceId, label } = input(p.CreateTabRequest, req);
    const { result } = await this.one(
      [
        "tab",
        "create",
        "--workspace",
        input(id, workspaceId),
        "--label",
        label,
        "--no-focus",
      ],
      creation("tab.create"),
      true,
    );
    return { tabId: result.tabId };
  }
  async splitPanel(req: p.CreatePanelRequest) {
    const { panelId, direction } = input(p.CreatePanelRequest, req);
    const schema = creation("panel.split");
    const { result } = await this.one(
      [
        "panel",
        "split",
        input(id, panelId),
        "--direction",
        direction,
        "--no-focus",
      ],
      schema.extend({ result: schema.shape.result.extend({ newPanelId: id }) }),
      true,
    );
    return { panelId: result.newPanelId };
  }
  async closePreview(req: p.CloseParams) {
    const { collection, id: target } = input(p.CloseParams, req);
    input(id, target);
    const kind =
      collection === "panels"
        ? "panel"
        : collection === "tabs"
          ? "tab"
          : "workspace";
    const targets: Target[] = [{ kind, id: target, label: null }];
    let revision: string;
    if (kind === "panel") {
      const s = await this.getSnapshot();
      revision = s.revision;
      for (const t of panelTerminals(findPanel(s, target)))
        targets.push({ kind: "terminal", id: t.terminalId, label: null });
    } else {
      const { source, result } = await this.one(
        [kind, "close", target, "--dry-run"],
        z.union([workspacePreview, tabPreview]),
      );
      revision = source.revision;
      if (kind === "workspace") {
        if (!("workspace" in result) || result.workspace.workspaceId !== target)
          throw new BridgeError("PROTOCOL_ERROR");
        targets[0]!.label = safeLabel(result.workspace.label);
      }
      if (
        kind === "tab" &&
        ("workspace" in result ||
          result.terminals.some((t) => t.boundTo.tabId !== target))
      )
        throw new BridgeError("PROTOCOL_ERROR");
      for (const t of result.terminals)
        targets.push({ kind: "terminal", id: t.terminalId, label: null });
    }
    return { targets, revision };
  }
  async closeResource(req: p.CloseParams): Promise<p.CloseResponse["data"]> {
    const { collection, id: target } = input(p.CloseParams, req),
      kind = collection.slice(0, -1);
    const mutation = envelope(
      "mutation.result",
      z.object({
        action: z.literal(kind + ".close"),
        outcome: z.enum(["committed", "accepted", "unchanged"]),
        closeRequestId: id.optional(),
      }),
    );
    const { result: r } = await this.one(
      [kind, "close", input(id, target), "--confirm"],
      z.union([mutation, closeOperation]),
      true,
    );
    if ("observation" in r) {
      if (r.family !== kind) throw new BridgeError("PROTOCOL_ERROR", "unknown");
      const status = r.observation.outcome.status.kind;
      return {
        operationId: r.observation.operationId,
        state:
          status === "closed"
            ? "closed"
            : status === "closing"
              ? "pending"
              : "unknown",
      };
    }
    return {
      state:
        r.outcome === "accepted"
          ? "pending"
          : r.outcome === "committed"
            ? "closed"
            : "unknown",
      ...(r.closeRequestId ? { operationId: r.closeRequestId } : {}),
    };
  }
  subscribeEvents(
    after: p.Cursor | undefined = undefined,
    onRecord: (r: p.UpstreamEventsV1) => void = () => {},
  ) {
    const proc = this.runner.run(
      [
        "events",
        "subscribe",
        ...(after
          ? ["--after-cursor", JSON.stringify(input(p.Cursor, after))]
          : []),
      ],
      (v) => onRecord(upstream(p.UpstreamEventsV1, v)),
    );
    proc.end();
    return proc;
  }
  openTerminalObserve(
    terminalId: string,
    cols: number,
    rows: number,
    emit: TerminalListener = () => {},
  ) {
    return new TerminalStream(
      this.runner,
      terminalId,
      cols,
      rows,
      "observe",
      false,
      emit,
    );
  }
  openTerminalControl(
    terminalId: string,
    cols: number,
    rows: number,
    takeover = false,
    emit: TerminalListener = () => {},
  ) {
    return new TerminalStream(
      this.runner,
      terminalId,
      cols,
      rows,
      "control",
      takeover,
      emit,
    );
  }
}
