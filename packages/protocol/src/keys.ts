import { z } from "zod";
export const SpecialKeyV1 = z.enum([
  "esc",
  "tab",
  "enter",
  "up",
  "down",
  "left",
  "right",
  "ctrl+c",
]);
export type SpecialKeyV1 = z.infer<typeof SpecialKeyV1>;
export const KEY_BYTES = {
  esc: [27],
  tab: [9],
  enter: [13],
  up: [27, 91, 65],
  down: [27, 91, 66],
  left: [27, 91, 68],
  right: [27, 91, 67],
  "ctrl+c": [3],
} as const satisfies Record<SpecialKeyV1, readonly number[]>;
export const KEY_BASE64 = {
  esc: "Gw==",
  tab: "CQ==",
  enter: "DQ==",
  up: "G1tB",
  down: "G1tC",
  left: "G1tE",
  right: "G1tD",
  "ctrl+c": "Aw==",
} as const satisfies Record<SpecialKeyV1, string>;
export const MAX_STREAMS_PER_CONN = 4;
export const HEARTBEAT_MS = 15000;
export const HEARTBEAT_TIMEOUT_MS = 30000;
export const MAX_FPS = 20;
export const RESIZE_DEBOUNCE_MS = 150;
export const MAX_INPUT_QUEUE_ITEMS = 32;
export const MAX_INPUT_QUEUE_BYTES = 65536;
export const MAX_CONN_QUEUE_BYTES = 16 * 1024 * 1024;
export const MAX_EVENT_RING_ITEMS = 4096;
export const MAX_EVENT_RING_BYTES = 8 * 1024 * 1024;
export const MAX_UPSTREAM_LINE_BYTES = 8 * 1024 * 1024;
export const MAX_CLIENT_MSG_BYTES = 128 * 1024;
