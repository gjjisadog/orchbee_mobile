import { z } from "zod";
import { PairingQrV1 } from "./v1.js";

export const TlsMode = z.enum(["spki", "ca"]);
export type TlsMode = z.infer<typeof TlsMode>;
const { origin, code, spkiSha256 } = PairingQrV1.shape;
export const PairingPayloadV2 = z
  .strictObject({
    v: z.literal(2),
    origin: z
      .string()
      .regex(/^https:\/\/[^\p{Cc}%/?#@\s\\]+$/u)
      .pipe(origin),
    tlsMode: TlsMode,
    spkiSha256: spkiSha256.or(z.literal("")).optional(),
    code,
    expiresAt: z.iso
      .datetime({ offset: true })
      .refine((s) => Number.isFinite(Date.parse(s)) && Date.parse(s) >= 1000),
    hostLabel: z
      .string()
      .regex(/^[^\p{Cc}]{1,80}$/u)
      .optional(),
  })
  .refine((p) => (p.tlsMode === "ca" ? !p.spkiSha256 : !!p.spkiSha256));
export type PairingPayloadV2 = z.infer<typeof PairingPayloadV2>;

export function encodePairingUri(payload: PairingPayloadV2) {
  const p = PairingPayloadV2.parse(payload);
  const fields = {
    v: "2",
    o: p.origin,
    t: p.tlsMode,
    ...(p.spkiSha256 ? { p: p.spkiSha256 } : {}),
    c: p.code,
    e: String(Math.floor(Date.parse(p.expiresAt) / 1000)),
    ...(p.hostLabel ? { n: p.hostLabel } : {}),
  };
  return (
    "orchbee://pair?" +
    Object.entries(fields)
      .map(([key, value]) => key + "=" + encodeURIComponent(value))
      .join("&")
  );
}

function invalid(): never {
  throw Error("Invalid pairing input");
}
export function parsePairingInput(raw: string): PairingPayloadV2 {
  if (raw.trimStart().startsWith("{")) {
    const old = PairingQrV1.parse(JSON.parse(raw));
    return PairingPayloadV2.parse({ ...old, v: 2, tlsMode: "spki" });
  }
  const prefix = "orchbee://pair?";
  if (!raw.startsWith(prefix) || /[#\s\p{Cc}]/u.test(raw)) invalid();
  const fields: Record<string, string> = {};
  for (const part of raw.slice(prefix.length).split("&")) {
    const match = /^([votpcen])=(.*)$/.exec(part);
    if (!match) invalid();
    const key = match[1]!;
    if (key in fields) invalid();
    fields[key] = decodeURIComponent(match[2]!.replaceAll("+", " "));
  }
  const { v, o, t, p, c, e, n } = fields;
  if (
    v !== "2" ||
    !e ||
    !/^(?:[1-9]\d{0,11})$/.test(e) ||
    Number(e) > 253402300799
  )
    invalid();
  return PairingPayloadV2.parse({
    v: 2,
    origin: o,
    tlsMode: t,
    ...(p !== undefined ? { spkiSha256: p } : {}),
    code: c,
    expiresAt: new Date(Number(e) * 1000).toISOString().replace(".000Z", "Z"),
    ...(n !== undefined ? { hostLabel: n } : {}),
  });
}
