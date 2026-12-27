import { z } from "zod";

export const Dec = z
  .string()
  .refine(
    (s) =>
      s.length <= 20 &&
      /^(0|[1-9][0-9]*)$/.test(s) &&
      BigInt(s) <= 0xffffffffffffffffn,
    "Expected decimal uint64",
  );
export type Dec = z.infer<typeof Dec>;
export const Id = z
  .string()
  .min(1)
  .regex(/^[^\p{Cc}]+$/u);
export type Id = z.infer<typeof Id>;
export const Cursor = z.strictObject({ epoch: Id, sequence: Dec });
export type Cursor = z.infer<typeof Cursor>;

export function parseUint64(dec: string) {
  return BigInt(Dec.parse(dec));
}
export function compareDec(a: string, b: string): -1 | 0 | 1 {
  const left = parseUint64(a),
    right = parseUint64(b);
  return left < right ? -1 : left > right ? 1 : 0;
}
export function isStrictlyAfter(a: string, b: string) {
  return compareDec(a, b) === 1;
}
export function compareCursorSameEpoch(a: Cursor, b: Cursor) {
  if (a.epoch !== b.epoch) throw new RangeError("Cursor epoch mismatch");
  return compareDec(a.sequence, b.sequence);
}
