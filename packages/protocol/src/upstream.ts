// Orchbee 0.1.0-beta.37. Keep only fields needed for Bridge projections.
import { z } from "zod";
import { Cursor, Dec, Id } from "./decimal.js";
import {
  Confirmation,
  CleanupStatus,
  InputStatus,
  dimension,
  grid,
  fitsGrid,
  utf8,
} from "./shared.js";
import { FrameV1, HistoryV1, Status } from "./v1.js";

const id = z.string().regex(/^[0-9a-f]{32}$/);
const count = z.int().nonnegative();
const session = { sessionId: id, revision: Dec };
const header = <S extends string>(schema: S) => ({
  schema: z.literal(schema),
  version: z.literal(1),
});
const object = z.record(z.string(), z.unknown());
const cursor = Cursor.extend({ epoch: id });
const gap = z.strictObject({ after: Dec, through: Dec });
const position = z.discriminatedUnion("kind", [
  z.strictObject({ kind: z.literal("journal"), cursor }),
  z.strictObject({
    kind: z.literal("probe"),
    sequence: Dec,
    subscriptionId: id,
  }),
]);
const event = z.object({
  event: z.enum([
    "workspace.created",
    "workspace.updated",
    "workspace.metadata_updated",
    "workspace.renamed",
    "workspace.moved",
    "workspace.reordered",
    "workspace.closed",
    "workspace.focused",
    "worktree.created",
    "worktree.opened",
    "worktree.removed",
    "tab.created",
    "tab.closed",
    "tab.focused",
    "tab.renamed",
    "tab.moved",
    "panel.created",
    "panel.closed",
    "panel.updated",
    "panel.focused",
    "panel.moved",
    "panel.exited",
    "panel.agent_detected",
    "panel.agent_status_changed",
    "panel.output_changed",
    "panel.output_matched",
    "panel.scroll_changed",
    "layout.updated",
  ]),
  position,
  workbenchRevision: Dec,
  workspaceId: id.nullable(),
  data: z.discriminatedUnion("kind", [
    z.object({
      kind: z.enum(["panel", "agent", "exited", "scroll"]),
      panel: z.object({ panelId: id }),
    }),
    z.object({
      kind: z.literal("output"),
      contentGeneration: Dec,
      contentRevision: Dec,
      panel: z.object({ panelId: id }),
    }),
    z.object({
      kind: z.enum([
        "workspace",
        "workspace-order",
        "workspace-metadata",
        "tab",
        "layout",
        "worktree",
        "client",
      ]),
    }),
  ]),
});
const subscription = { cursor, subscriptionId: id };
const outcome = z.discriminatedUnion("kind", [
  z.object({
    kind: z.literal("opened"),
    ...subscription,
    existing: z.boolean(),
  }),
  z.object({ kind: z.literal("matched"), ...subscription, event }),
  z.object({
    kind: z.literal("events"),
    ...subscription,
    events: z.array(event),
    gap: gap.nullable(),
    more: z.boolean(),
  }),
  z.object({ kind: z.literal("gap"), ...subscription, gap }),
  z.object({ kind: z.literal("timed-out"), ...subscription }),
  z.object({ kind: z.literal("closed"), subscriptionId: id }),
  z.object({
    kind: z.literal("failed"),
    reason: z.enum([
      "denied",
      "invalid-intent",
      "invalid-regex",
      "session-mismatch",
      "unavailable",
      "busy",
      "conflict",
      "not-found",
      "cursor-epoch",
      "cursor-ahead",
      "source-changed",
      "source-unavailable",
      "physical-unknown",
      "revision-exhausted",
    ]),
  }),
]);
const events = {
  ...header("orchbee.events.stream"),
  source: z.object({ kind: z.literal("server"), ...session }),
};
export const UpstreamEventsV1 = z.discriminatedUnion("kind", [
  z.strictObject({
    ...events,
    kind: z.enum(["opened", "event", "gap"]),
    result: z.object({
      outcome,
      protocolVersion: z.literal(1),
      requestId: id,
      sessionId: id,
    }),
  }),
  z.strictObject({
    ...events,
    kind: z.literal("closed"),
    result: z.object({
      cleanup: z.enum(["closed", "session-released", "not-opened"]),
      reason: z.enum([
        "completed",
        "timeout",
        "history-lost",
        "physical-unknown",
        "refused",
        "cancelled",
        "protocol-invalid",
        "transport-loss",
        "service-unavailable",
        "internal-failure",
        "output-too-large",
        "denied",
        "invalid-usage",
      ]),
    }),
  }),
]);

const pixel = count.max(4096);
const acceptedBytes = count.max(262144);
const reason = z.string().min(1).max(80);
const control = z.discriminatedUnion("kind", [
  z.strictObject({ kind: z.literal("input-accepted"), acceptedBytes }),
  z.strictObject({ kind: z.literal("scroll-accepted") }),
  z.strictObject({ kind: z.enum(["rejected", "unavailable"]), reason }),
  z.strictObject({ kind: z.literal("outcome-unknown") }),
  z.strictObject({
    kind: z.literal("failed"),
    reason,
    acceptedBytes,
    deliveryMayBeUnknown: z.literal(true),
  }),
  z.strictObject({
    kind: z.literal("resized"),
    geometry: z
      .strictObject({
        columns: dimension,
        rows: dimension,
        cellPixelHeight: pixel,
        cellPixelWidth: pixel,
      })
      .refine((g) => g.columns * g.rows <= 262144),
  }),
]);
const terminal = header("orchbee.terminal.stream");
export const UpstreamTerminalV1 = z.discriminatedUnion("kind", [
  z.strictObject({
    ...terminal,
    kind: z.literal("opened"),
    source: z.strictObject({
      ...session,
      attachmentId: id,
      hostEpoch: id,
      terminalId: id,
      viewerId: id,
      workerId: id,
    }),
    result: z
      .strictObject({
        width: dimension,
        height: dimension,
        mode: z.enum(["observe", "control"]),
        controllerId: id.optional(),
      })
      .refine(
        (g) =>
          g.width * g.height <= 262144 &&
          (g.mode === "control") === !!g.controllerId,
      ),
  }),
  z.strictObject({ ...terminal, kind: z.literal("frame"), result: FrameV1 }),
  z.strictObject({
    ...terminal,
    kind: z.literal("history"),
    result: HistoryV1,
  }),
  z.strictObject({
    ...terminal,
    kind: z.literal("reset"),
    result: z.strictObject({
      reason: z.enum([
        "projection-blocked",
        "base-mismatch",
        "decoder-rejected",
        "dimensions-mismatch",
        "generation-mismatch",
        "identity-mismatch",
        "sequence-gap",
        "store-reset",
        "history-pending",
        "history-recovering",
        "resynchronize",
      ]),
    }),
  }),
  z.strictObject({
    ...terminal,
    kind: z.literal("control"),
    result: z.strictObject({
      ordinal: Dec,
      operation: z.enum(["acquire", "parse", "input", "resize", "scroll"]),
      outcome: control,
    }),
  }),
  z.strictObject({
    ...terminal,
    kind: z.literal("closed"),
    result: z.strictObject({
      cleanup: z.enum(["not-attached", "session-released", "detached"]),
      reason: z.enum([
        "ambiguous",
        "cancelled",
        "check-failed",
        "denied",
        "incompatible",
        "internal-failure",
        "invalid-identifier",
        "invalid-usage",
        "not-found",
        "outcome-unknown",
        "output-too-large",
        "protocol-invalid",
        "rejected",
        "service-unavailable",
        "connection-capacity",
        "timeout",
        "transport-loss",
        "stdin-eof",
        "released",
      ]),
    }),
  }),
]);
export const UpstreamControlInputV1 = z.union([
  z.strictObject({ type: z.literal("terminal.input"), text: utf8(262144) }),
  z.strictObject({
    type: z.literal("terminal.input"),
    bytes: z
      .base64()
      .max(349528)
      .refine((s) => Buffer.byteLength(s, "base64") <= 262144),
  }),
  z
    .strictObject({
      type: z.literal("terminal.resize"),
      ...grid,
      cell_height_px: pixel.optional(),
      cell_width_px: pixel.optional(),
    })
    .refine(fitsGrid),
  z.strictObject({
    type: z.literal("terminal.scroll"),
    direction: z.enum(["up", "down"]),
    lines: z.int().min(1).max(65535),
    source: z.enum(["wheel", "page_key"]).optional(),
    column: count.max(65535).optional(),
    row: count.max(65535).optional(),
    modifiers: count.max(63).optional(),
  }),
  z.strictObject({ type: z.literal("terminal.release") }),
]);

const snapshotSource = z.object({
  kind: z.literal("workbench-snapshot"),
  ...session,
});
const presentation = z.object({
  presentationId: id,
  label: z.string(),
  customLabel: z.string().nullable(),
  binding: z.object({ terminalId: id, workerId: id }).nullable(),
});
const panel = z.union([
  z.object({
    kind: z.literal("panel"),
    panelId: id,
    primaryPresentation: presentation,
    childPresentations: z.array(presentation),
  }),
  z.object({
    kind: z.literal("panel"),
    panelId: id,
    content: z.object({
      kind: z.literal("file"),
      contentId: id,
      machine: z.union([z.literal("local"), id]),
      label: z.string(),
    }),
  }),
]);
type Tree =
  | z.infer<typeof panel>
  | {
      kind: "split";
      orientation: "horizontal" | "vertical";
      splitId: string;
      children: { slotId: string; node: Tree }[];
    };
const tree: z.ZodType<Tree> = z.lazy(() =>
  z.union([
    panel,
    z.object({
      kind: z.literal("split"),
      orientation: z.enum(["horizontal", "vertical"]),
      splitId: id,
      children: z.array(z.object({ slotId: id, node: tree })).length(2),
    }),
  ]),
);
const workspace = z.object({
  workspaceId: id,
  terminalContextId: id,
  label: z.string(),
  projectId: id.nullable(),
  primaryDirectoryId: id.nullable(),
  terminalDirectory: z.string().optional(),
  automaticLabel: z.boolean().optional(),
});
const context = z.object({
  terminalContextId: id,
  groups: z.array(object),
  tabs: z.array(
    z.object({
      tabId: id,
      groupId: id.nullable(),
      label: z.string(),
      pinned: z.boolean(),
      automaticLabel: z.boolean().optional(),
      root: tree,
    }),
  ),
});
export const UpstreamSnapshotV1 = z.object({
  ...header("orchbee.api.snapshot"),
  source: snapshotSource,
  result: z.object({
    snapshot: z.object({
      kind: z.literal("workbench.snapshot"),
      protocolVersion: z.literal(1),
      ...session,
      navigation: z.object({
        directories: z.array(
          z.object({
            directoryId: id,
            workerId: id,
            path: z.string().optional(),
            machine: z.string().optional(),
          }),
        ),
        projects: z.array(z.object({ projectId: id, label: z.string() })),
        workspaceOrder: z.array(id).optional(),
        workspaces: z.array(workspace),
      }),
      terminalContexts: z.array(context),
    }),
  }),
});

const agentSource = z.discriminatedUnion("kind", [
  z.object({
    kind: z.literal("agent-projection"),
    sessionId: id,
    canonicalRevision: count,
    reportRevision: Dec,
    workbenchRevision: Dec,
  }),
  z.object({ kind: z.literal("agent-read"), requestId: id }),
]);
const unsupported = z.strictObject({ kind: z.literal("unsupported") });
const placement = z.object({
  terminalId: id,
  workspaceId: id.nullable(),
  terminalContextId: id,
  tabId: id,
  panelId: id,
  presentationId: id,
});
const agentTerminal = z.object({
  sequence: Dec,
  provider: z.string(),
  state: Status,
});
const agent = z.object({
  provider: z.string(),
  status: z.enum([...Status.options, "ended"]),
  source: z.enum(["canonical", "terminal", "both"]),
  placement: placement.nullable(),
  terminal: agentTerminal.nullable(),
});
const row = agent.extend({
  ordinal: count.min(1).max(4096),
  source: z.enum([...agent.shape.source.options, "last-heard"]),
  name: z.union([z.string(), unsupported]).nullish(),
  handle: z.string().nullish(),
  placement: z.union([placement, unsupported]).nullable(),
  terminal: z.union([agentTerminal, unsupported]).nullable(),
  workspaceLabel: z.string().nullish(),
});
export const UpstreamAgentListV1 = z.object({
  ...header("orchbee.agent.list"),
  source: agentSource,
  result: z.object({
    kind: z.literal("listed"),
    clientId: z.union([id, unsupported]).nullable(),
    items: z.array(row),
    revision: count,
    nextCursor: z
      .string()
      .max(1024)
      .regex(/^(u1\.[A-Za-z0-9_-]+|v1\.[A-Za-z0-9_-]{59}\.[A-Za-z0-9_-]{43})$/)
      .nullable(),
  }),
});
export const UpstreamAgentGetV1 = z
  .object({
    ...header("orchbee.agent.get"),
    source: agentSource,
    result: z.object({
      kind: z.literal("projected"),
      agent: z.union([agent, unsupported]),
      detection: object.nullable(),
      explanation: object.nullable(),
      inspection: object,
    }),
  })
  .transform(({ result, ...rest }) => ({
    ...rest,
    result: { kind: result.kind, agent: result.agent },
  }));

const receipt = z
  .object({
    action: z.literal("terminal.send"),
    requestId: id,
    sessionId: id,
    workerId: id,
    terminalId: id,
    inputStatus: InputStatus,
    cleanupStatus: CleanupStatus,
    payloadKind: z.enum(["text", "key", "bytes", "paste", "sequence"]),
    records: z.int().min(1).max(64),
    recordsAccepted: count.max(64),
    firstStoppedRecord: count.max(64),
    acceptedEncodedBytes: count.max(67108864),
    recordBytes: z.int().min(1).max(1048576).optional(),
    reason: z
      .enum([
        "host-input-backpressure",
        "host-input-invalid",
        "host-input-limit-exceeded",
        "host-input-unavailable",
        "host-protocol-fault",
        "host-rejected",
        "host-unavailable",
        "server-busy",
        "stale-host-epoch",
        "stale-worker-generation",
        "terminal-runtime-unavailable",
        "terminal-unavailable",
        "worker-unavailable",
        "input-budget-exhausted",
      ])
      .optional(),
    target: z
      .object({
        hostEpoch: id,
        hostTerminalId: id,
        workerGeneration: Dec.refine((s) => s !== "0"),
      })
      .optional(),
  })
  .refine((r) => {
    if (r.recordsAccepted > r.records || r.firstStoppedRecord > r.records)
      return false;
    if (["text", "bytes", "paste"].includes(r.payloadKind) && !r.recordBytes)
      return false;
    if (
      (r.cleanupStatus !== "not-needed" || r.inputStatus === "unknown") &&
      !r.target
    )
      return false;
    if (
      ["not-submitted", "rejected", "partial-accepted"].includes(
        r.inputStatus,
      ) &&
      !r.reason
    )
      return false;
    if (["accepted", "partial-accepted"].includes(r.inputStatus))
      return r.recordsAccepted > 0 && r.cleanupStatus !== "not-needed";
    return r.inputStatus !== "unknown" || r.cleanupStatus !== "confirmed";
  });
const sendSource = z.object({
  kind: z.literal("terminal.send"),
  requestId: id,
  sessionId: id,
  snapshotRevision: Dec,
});
export const UpstreamTerminalSendV1 = z.object({
  ...header("orchbee.terminal.send"),
  source: sendSource,
  result: receipt,
});
const sender = z.object({
  terminalId: id,
  handle: z.string(),
  name: z.string().nullable(),
  provider: Id,
});
export const UpstreamAgentSendV1 = z.object({
  ...header("orchbee.agent.send"),
  source: sendSource,
  result: z.object({
    kind: z.literal("sent"),
    agent: sender,
    sender: z.union([
      sender.extend({ kind: z.literal("agent") }),
      z.object({ kind: z.enum(["none", "unknown"]) }),
    ]),
    state: Status,
    submission: UpstreamTerminalSendV1,
  }),
});
export const UpstreamAgentStartV1 = z.object({
  ...header("orchbee.agent.start"),
  result: z
    .object({
      kind: z.literal("started"),
      confirmation: Confirmation,
      providerId: Id,
      elapsedMs: count,
      submission: UpstreamTerminalSendV1.nullable(),
      interactiveReady: z.boolean(),
      place: z.enum(["new-tab", "here", "split-right", "split-down", "child"]),
      panelId: id,
      terminalId: id.optional(),
      sessionId: Id.optional(),
    })
    .refine(
      (r) =>
        (r.place === "child") === !!r.terminalId &&
        (r.confirmation === "session") === !!r.sessionId &&
        (!["session", "observed"].includes(r.confirmation) ||
          r.interactiveReady) &&
        (r.confirmation === "launched"
          ? r.submission === null && r.place !== "here"
          : r.submission !== null),
    ),
});
export const UpstreamTerminalOutputV1 = z.object({
  ...header("orchbee.terminal.output"),
  source: snapshotSource,
  result: z.object({
    content: z.object({
      text: z.string(),
      firstRow: Dec.nullable(),
      lastRow: Dec.nullable(),
      physicalRows: count,
      startsMidLine: z.boolean(),
      endsMidLine: z.boolean(),
    }),
    cursor: Id.nullable(),
    encoding: z.enum(["text", "ansi"]),
    observed: z.object({
      alternateScreen: z.boolean(),
      capacityOmittedRows: Dec,
      columns: dimension,
      generation: Dec,
      revision: Dec,
      screenRows: dimension,
      totalRows: Dec,
      windowRows: count,
      windowStart: Dec,
    }),
    selection: z.object({
      lines: count.nullable(),
      source: z.enum(["visible", "recent", "recent-unwrapped", "detection"]),
    }),
    terminal: z.object({
      terminalId: id,
      workerId: id,
      boundTo: z.object({
        panelId: id,
        presentationId: id,
        tabId: id,
        terminalContextId: id,
      }),
    }),
  }),
});
export const UpstreamFailureV1 = z.object({
  schema: z.enum([
    "orchbee.cli.failure",
    "orchbee.cli.failure.agent",
    "orchbee.cli.failure.agent-names",
    "orchbee.cli.failure.agent-projection",
    "orchbee.cli.failure.agent-prompt",
    "orchbee.cli.failure.agent-runtime",
    "orchbee.cli.failure.agent-send",
    "orchbee.cli.failure.agent-start",
    "orchbee.cli.failure.browser",
    "orchbee.cli.failure.client-control",
    "orchbee.cli.failure.client-query",
    "orchbee.cli.failure.command",
    "orchbee.cli.failure.configuration",
    "orchbee.cli.failure.diagnostics",
    "orchbee.cli.failure.events",
    "orchbee.cli.failure.graphics",
    "orchbee.cli.failure.launch-profile",
    "orchbee.cli.failure.layout",
    "orchbee.cli.failure.layout-apply",
    "orchbee.cli.failure.lent",
    "orchbee.cli.failure.machine-route",
    "orchbee.cli.failure.panel-move",
    "orchbee.cli.failure.process-info",
    "orchbee.cli.failure.processes",
    "orchbee.cli.failure.schema-export",
    "orchbee.cli.failure.source",
    "orchbee.cli.failure.tab-move",
    "orchbee.cli.failure.workbench-query",
    "orchbee.cli.failure.workspace-move",
    "orchbee.cli.failure.worktree",
  ]),
  version: z.literal(1),
  failure: z.object({
    kind: z.enum([
      "ambiguous",
      "cancelled",
      "check-failed",
      "denied",
      "incompatible",
      "internal-failure",
      "invalid-identifier",
      "invalid-usage",
      "not-found",
      "outcome-unknown",
      "output-too-large",
      "protocol-invalid",
      "rejected",
      "service-unavailable",
      "connection-capacity",
      "timeout",
      "transport-loss",
    ]),
    details: object.optional(),
  }),
  source: object.optional(),
});
export type UpstreamEventsV1 = z.infer<typeof UpstreamEventsV1>;
export type UpstreamTerminalV1 = z.infer<typeof UpstreamTerminalV1>;
export type UpstreamControlInputV1 = z.infer<typeof UpstreamControlInputV1>;
export type UpstreamSnapshotV1 = z.infer<typeof UpstreamSnapshotV1>;
export type UpstreamAgentListV1 = z.infer<typeof UpstreamAgentListV1>;
export type UpstreamAgentGetV1 = z.infer<typeof UpstreamAgentGetV1>;
export type UpstreamTerminalSendV1 = z.infer<typeof UpstreamTerminalSendV1>;
export type UpstreamAgentSendV1 = z.infer<typeof UpstreamAgentSendV1>;
export type UpstreamAgentStartV1 = z.infer<typeof UpstreamAgentStartV1>;
export type UpstreamTerminalOutputV1 = z.infer<typeof UpstreamTerminalOutputV1>;
export type UpstreamFailureV1 = z.infer<typeof UpstreamFailureV1>;
