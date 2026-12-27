import { z } from "zod";
export const utf8 = (max: number) =>
  z.string().refine((s) => new TextEncoder().encode(s).length <= max);
export const inputText = utf8(16 * 1024).min(1);
export const dimension = z.int().min(1).max(4096);
export const grid = { cols: dimension, rows: dimension };
export const fitsGrid = ({ cols, rows }: { cols: number; rows: number }) =>
  cols * rows <= 262144;
export const scroll = {
  direction: z.enum(["up", "down"]),
  lines: z.int().min(1).max(100),
};
export const InputStatus = z.enum([
  "accepted",
  "not-submitted",
  "rejected",
  "partial-accepted",
  "unknown",
]);
export const CleanupStatus = z.enum(["not-needed", "confirmed", "unconfirmed"]);
export const Confirmation = z.enum(["session", "observed", "sent", "launched"]);
