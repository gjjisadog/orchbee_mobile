import { z } from "zod";
import { Cursor, Dec, Id } from "./decimal.js";
import {
  SpecialKeyV1,
  HEARTBEAT_MS,
  MAX_STREAMS_PER_CONN,
  MAX_UPSTREAM_LINE_BYTES,
} from "./keys.js";
import {
  Confirmation,
  CleanupStatus,
  InputStatus,
  dimension,
  grid,
  fitsGrid,
  inputText,
  scroll,
  utf8,
} from "./shared.js";

export const Status = z.enum([
  "idle",
  "working",
  "blocked",
  "done",
  "error",
  "unknown",
]);
export const DeliveryState = z.enum(["none", "partial", "unknown", "accepted"]);
export const DeviceScope = z.enum(["read", "write", "manage", "takeover"]);
export const ErrorCode = z.enum([
  "BAD_REQUEST",
  "UNAUTHORIZED",
  "FORBIDDEN",
  "NOT_FOUND",
  "CONFLICT",
  "BUSY",
  "STALE_WRITE",
  "PARTIAL",
  "UNKNOWN",
  "CLEANUP_UNKNOWN",
  "RATE_LIMITED",
  "PAYLOAD_TOO_LARGE",
  "PROTOCOL_ERROR",
  "UPSTREAM_UNAVAILABLE",
  "UPSTREAM_TIMEOUT",
]);
export const ErrorEnvelope = z.strictObject({
  requestId: Id,
  error: z.strictObject({
    code: ErrorCode,
    message: z.string(),
    retryable: z.boolean(),
    delivery: DeliveryState,
  }),
});
export const SuccessEnvelope = <T extends z.ZodType>(data: T) =>
  z.strictObject({ requestId: Id, data });
export type SuccessEnvelope<T> = { requestId: Id; data: T };

const binding = { terminalId: Id, presentationId: Id };
export const AgentV1 = z.strictObject({
  ...binding,
  panelId: Id,
  name: z.string().nullable(),
  provider: z.string(),
  status: Status,
  sequence: Dec.nullable(),
});
const panel = z.strictObject({
  kind: z.literal("panel"),
  panelId: Id,
  terminals: z.array(z.strictObject(binding)),
});
export type NodeV1 =
  | z.infer<typeof panel>
  | { kind: "split"; orientation: string; children: [NodeV1, NodeV1] };
export const NodeV1: z.ZodType<NodeV1> = z.lazy(() =>
  z.discriminatedUnion("kind", [
    panel,
    z.strictObject({
      kind: z.literal("split"),
      orientation: z.string(),
      children: z.tuple([NodeV1, NodeV1]),
    }),
  ]),
);
export const TabV1 = z.strictObject({
  tabId: Id,
  label: z.string(),
  root: NodeV1,
});
export const WorkspaceV1 = z.strictObject({
  workspaceId: Id,
  label: z.string(),
  tabs: z.array(TabV1),
});
export const SnapshotV1 = z.strictObject({
  sessionId: Id,
  revision: Dec,
  cursor: Cursor,
  agents: z.array(AgentV1),
  workspaces: z.array(WorkspaceV1),
});

const label = z
  .string()
  .regex(/^[^\p{Cc}]{1,80}$/u)
  .refine((s) => s.trim() !== "" && !s.trimStart().startsWith("-"));
const secret = (bytes: number) =>
  z
    .string()
    .regex(/^[A-Za-z0-9_-]+$/)
    .refine((s) => {
      const value = Buffer.from(s, "base64url");
      return value.length >= bytes && value.toString("base64url") === s;
    });
const code = secret(16),
  expiresAt = z.iso.datetime();
export const PairingQrV1 = z.strictObject({
  v: z.literal(1),
  origin: z
    .url({ protocol: /^https$/ })
    .refine((s) => /^https:\/\/[^/?#@\s\\]+$/.test(s)),
  spkiSha256: z
    .base64()
    .length(44)
    .refine(
      (s) =>
        Buffer.from(s, "base64").length === 32 &&
        Buffer.from(s, "base64").toString("base64") === s,
    ),
  code,
  expiresAt,
});
export const WriteHeaders = z.strictObject({
  "idempotency-key": z.uuid(),
  "if-match": z
    .string()
    .refine(
      (s) =>
        s.startsWith('"') &&
        s.endsWith('"') &&
        Dec.safeParse(s.slice(1, -1)).success,
    ),
});
const resourceId = Id.refine((s) => !s.startsWith("-"));
export const ResourceParams = z.strictObject({ id: resourceId });
export const CloseParams = ResourceParams.extend({
  collection: z.enum(["workspaces", "tabs", "panels"]),
});
const empty = z.strictObject({});
export const HealthRequest = empty;
export const HealthResponse = SuccessEnvelope(
  z.strictObject({ v: z.literal(1), ready: z.boolean() }),
);
export const PairRequest = z.strictObject({ code, deviceName: label });
export const PairResponse = SuccessEnvelope(
  z.strictObject({
    deviceId: Id,
    token: secret(32),
    expiresAt,
    scopes: z.array(DeviceScope),
  }),
);
export const RevokeDeviceRequest = empty;
export const RevokeDeviceResponse = SuccessEnvelope(
  z.strictObject({ revoked: z.literal(true) }),
);
export const SnapshotRequest = empty;
export const SnapshotResponse = SuccessEnvelope(SnapshotV1);
export const ListAgentsRequest = empty;
export const ListAgentsResponse = SuccessEnvelope(
  z.strictObject({ agents: z.array(AgentV1) }),
);
export const GetAgentRequest = empty;
export const GetAgentResponse = SuccessEnvelope(AgentV1);
export const ReadAgentRequest = z.strictObject({
  lines: z
    .union([
      z.int(),
      z
        .string()
        .regex(/^[1-9]\d{0,2}$/)
        .transform(Number),
    ])
    .pipe(z.int().min(1).max(500))
    .default(40),
});
export const ReadAgentResponse = SuccessEnvelope(
  z.strictObject({ text: utf8(65536), truncated: z.boolean() }),
);
export const StartAgentRequest = z.strictObject({
  program: z.string().regex(/^[a-z0-9][a-z0-9._-]{0,31}$/),
  panelId: resourceId,
  task: inputText.optional(),
});
export const StartAgentResponse = SuccessEnvelope(
  z.strictObject({
    panelId: Id,
    terminalId: Id.optional(),
    confirmation: Confirmation,
    interactiveReady: z.boolean(),
  }),
);
export const SendAgentRequest = z.strictObject({ text: inputText });
export const SendAgentResponse = SuccessEnvelope(
  z.strictObject({ state: Status, inputStatus: InputStatus }),
);
export const SendKeysRequest = z.strictObject({
  keys: z.array(SpecialKeyV1).min(1).max(64),
  expectedStatus: Status,
  expectedSequence: Dec,
});
export const SendKeysResponse = SuccessEnvelope(
  z.strictObject({
    inputStatus: InputStatus,
    recordsAccepted: z.int().min(0).max(64),
    cleanupStatus: CleanupStatus,
  }),
);
export const CreateWorkspaceRequest = z.strictObject({ label });
export const CreateWorkspaceResponse = SuccessEnvelope(
  z.strictObject({ workspaceId: Id }),
);
export const CreateTabRequest = z.strictObject({
  workspaceId: resourceId,
  label,
});
export const CreateTabResponse = SuccessEnvelope(z.strictObject({ tabId: Id }));
export const CreatePanelRequest = z.strictObject({
  panelId: resourceId,
  direction: z.enum(["left", "right", "up", "down"]),
});
export const CreatePanelResponse = SuccessEnvelope(
  z.strictObject({ panelId: Id }),
);
export const ClosePreviewRequest = empty;
export const ClosePreviewResponse = SuccessEnvelope(
  z.strictObject({
    targets: z.array(
      z.strictObject({
        kind: z.enum(["workspace", "tab", "panel", "terminal"]),
        id: Id,
        label: z.string().nullable(),
      }),
    ),
    revision: Dec,
    confirmId: Id,
  }),
);
export const CloseRequest = z.strictObject({ confirmId: Id });
export const CloseResponse = SuccessEnvelope(
  z.strictObject({
    state: z.enum(["closed", "pending", "unknown"]),
    operationId: Id.optional(),
  }),
);

const rid = { rid: Id },
  sub = { ...rid, sid: Id },
  write = { ...sub, lease: Id, n: Dec.refine((s) => s !== "0") };
export const RequestV1 = z.discriminatedUnion("type", [
  z.strictObject({
    ...rid,
    type: z.literal("events.sub"),
    sessionId: Id,
    after: Cursor,
  }),
  z.strictObject({ ...rid, type: z.literal("events.unsub") }),
  z
    .strictObject({
      ...sub,
      type: z.literal("term.sub"),
      terminalId: resourceId,
      ...grid,
    })
    .refine(fitsGrid),
  z.strictObject({ ...sub, type: z.literal("term.unsub") }),
  z.strictObject({ ...sub, type: z.literal("term.release") }),
  z.strictObject({
    ...sub,
    type: z.literal("term.acquire"),
    takeover: z.boolean(),
  }),
  z.strictObject({ ...write, type: z.literal("term.input"), text: inputText }),
  z.strictObject({ ...write, type: z.literal("term.key"), key: SpecialKeyV1 }),
  z
    .strictObject({ ...write, type: z.literal("term.resize"), ...grid })
    .refine(fitsGrid),
  z.strictObject({ ...write, type: z.literal("term.scroll"), ...scroll }),
]);
const screen = {
  encoding: z.literal("ansi"),
  full: z.literal(true),
  sequence: Dec,
  generation: Dec,
  revision: Dec,
  width: dimension,
  height: dimension,
  bytes: z.base64().max(MAX_UPSTREAM_LINE_BYTES),
};
const fitsScreen = ({ width, height }: { width: number; height: number }) =>
  width * height <= 262144;
export const ScreenV1 = z.strictObject(screen).refine(fitsScreen);
export const FrameV1 = z
  .strictObject({ ...screen, sourceWidth: dimension, sourceHeight: dimension })
  .refine(fitsScreen)
  .refine((s) => s.sourceWidth * s.sourceHeight <= 262144);
export const HistoryV1 = z
  .strictObject({ ...screen, startRow: Dec, totalRows: Dec })
  .refine(fitsScreen);
const stream = { sid: Id, streamId: Id },
  acceptedBytes = z.int().nonnegative().optional();
export const PushV1 = z.discriminatedUnion("type", [
  z.strictObject({
    type: z.literal("hello"),
    v: z.literal(1),
    connectionId: Id,
    sessionId: Id,
    heartbeatMs: z.literal(HEARTBEAT_MS),
    maxStreams: z.literal(MAX_STREAMS_PER_CONN),
  }),
  z.strictObject({
    type: z.literal("ack"),
    ...rid,
    sid: Id.optional(),
    lease: Id.optional(),
    acceptedBytes,
  }),
  z.strictObject({
    type: z.literal("error"),
    ...rid,
    code: ErrorCode,
    delivery: DeliveryState,
    acceptedBytes,
  }),
  z.strictObject({
    type: z.literal("event"),
    cursor: Cursor,
    name: z.string(),
    workspaceId: Id.optional(),
    panelId: Id.optional(),
  }),
  z.strictObject({ type: z.literal("events.gap"), reason: z.string() }),
  z.strictObject({
    type: z.literal("term.opened"),
    ...stream,
    mode: z.enum(["observe", "control"]),
  }),
  z.strictObject({ type: z.literal("term.frame"), ...stream, screen: FrameV1 }),
  z.strictObject({
    type: z.literal("term.history"),
    ...stream,
    screen: HistoryV1,
  }),
  z.strictObject({
    type: z.literal("term.reset"),
    ...stream,
    reason: z.string(),
  }),
  z.strictObject({
    type: z.literal("term.closed"),
    ...stream,
    reason: z.string(),
  }),
]);
export type Status = z.infer<typeof Status>;
export type DeliveryState = z.infer<typeof DeliveryState>;
export type DeviceScope = z.infer<typeof DeviceScope>;
export type ErrorCode = z.infer<typeof ErrorCode>;
export type ErrorEnvelope = z.infer<typeof ErrorEnvelope>;
export type AgentV1 = z.infer<typeof AgentV1>;
export type TabV1 = z.infer<typeof TabV1>;
export type WorkspaceV1 = z.infer<typeof WorkspaceV1>;
export type SnapshotV1 = z.infer<typeof SnapshotV1>;
export type PairingQrV1 = z.infer<typeof PairingQrV1>;
export type WriteHeaders = z.infer<typeof WriteHeaders>;
export type ResourceParams = z.infer<typeof ResourceParams>;
export type CloseParams = z.infer<typeof CloseParams>;
export type HealthRequest = z.infer<typeof HealthRequest>;
export type HealthResponse = z.infer<typeof HealthResponse>;
export type PairRequest = z.infer<typeof PairRequest>;
export type PairResponse = z.infer<typeof PairResponse>;
export type RevokeDeviceRequest = z.infer<typeof RevokeDeviceRequest>;
export type RevokeDeviceResponse = z.infer<typeof RevokeDeviceResponse>;
export type SnapshotRequest = z.infer<typeof SnapshotRequest>;
export type SnapshotResponse = z.infer<typeof SnapshotResponse>;
export type ListAgentsRequest = z.infer<typeof ListAgentsRequest>;
export type ListAgentsResponse = z.infer<typeof ListAgentsResponse>;
export type GetAgentRequest = z.infer<typeof GetAgentRequest>;
export type GetAgentResponse = z.infer<typeof GetAgentResponse>;
export type ReadAgentRequest = z.infer<typeof ReadAgentRequest>;
export type ReadAgentResponse = z.infer<typeof ReadAgentResponse>;
export type StartAgentRequest = z.infer<typeof StartAgentRequest>;
export type StartAgentResponse = z.infer<typeof StartAgentResponse>;
export type SendAgentRequest = z.infer<typeof SendAgentRequest>;
export type SendAgentResponse = z.infer<typeof SendAgentResponse>;
export type SendKeysRequest = z.infer<typeof SendKeysRequest>;
export type SendKeysResponse = z.infer<typeof SendKeysResponse>;
export type CreateWorkspaceRequest = z.infer<typeof CreateWorkspaceRequest>;
export type CreateWorkspaceResponse = z.infer<typeof CreateWorkspaceResponse>;
export type CreateTabRequest = z.infer<typeof CreateTabRequest>;
export type CreateTabResponse = z.infer<typeof CreateTabResponse>;
export type CreatePanelRequest = z.infer<typeof CreatePanelRequest>;
export type CreatePanelResponse = z.infer<typeof CreatePanelResponse>;
export type ClosePreviewRequest = z.infer<typeof ClosePreviewRequest>;
export type ClosePreviewResponse = z.infer<typeof ClosePreviewResponse>;
export type CloseRequest = z.infer<typeof CloseRequest>;
export type CloseResponse = z.infer<typeof CloseResponse>;
export type RequestV1 = z.infer<typeof RequestV1>;
export type ScreenV1 = z.infer<typeof ScreenV1>;
export type FrameV1 = z.infer<typeof FrameV1>;
export type HistoryV1 = z.infer<typeof HistoryV1>;
export type PushV1 = z.infer<typeof PushV1>;
