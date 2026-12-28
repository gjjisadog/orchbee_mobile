import { readFileSync } from "node:fs";
import { it, expect } from "vitest";
import {
  PairingPayloadV2,
  parsePairingInput,
  encodePairingUri,
} from "../src/index.js";
const { ca, spki, legacy } = JSON.parse(
  readFileSync(
    new URL("../fixtures/pairing-uri.v2.json", import.meta.url),
    "utf8",
  ),
);
for (const sample of [ca, spki])
  it("round trips " + sample.expected.tlsMode, () => {
    expect(parsePairingInput(sample.uri)).toEqual(sample.expected);
    expect(encodePairingUri(sample.expected)).toBe(sample.uri);
  });
it("normalizes v1 JSON including formatted fixtures", () => {
  expect(parsePairingInput(legacy.json)).toEqual(legacy.expected);
  expect(
    parsePairingInput(
      readFileSync(
        new URL("../fixtures/pairing-qr.v1.json", import.meta.url),
        "utf8",
      ),
    ),
  ).toEqual(legacy.expected);
  expect(() =>
    parsePairingInput(legacy.json.replace("https", "http")),
  ).toThrow();
});
it("encodes pins, Unicode and timestamps to UTC whole seconds", () => {
  const p = {
    ...spki.expected,
    hostLabel: "😀".repeat(80),
    spkiSha256: Buffer.alloc(32, 251).toString("base64"),
    expiresAt: "2030-01-01T08:02:00.999+08:00",
  };
  expect(parsePairingInput(encodePairingUri(p))).toEqual({
    ...p,
    expiresAt: spki.expected.expiresAt,
  });
  expect(
    PairingPayloadV2.safeParse({ ...ca.expected, spkiSha256: "" }).success,
  ).toBe(true);
});
it.each(["&x=1", "&c=duplicate", "&n=abc", "&p=bad", "#frag", "&", "\n"])(
  "rejects suffix %j",
  (suffix) => {
    expect(() => parsePairingInput(ca.uri + suffix)).toThrow();
  },
);
it.each([
  ["https", "http"],
  ["https", "https%00"],
  ["bridge", "user%40bridge"],
  ["bridge", "bridge%2Fpath"],
  ["t=ca", "t=spki"],
  ["v=2", "v=1"],
  ["v=2", "v=%zz"],
  ["c=AA", "c=+"],
  ["n=", "n=%0A"],
  ["n=", "n=%FF"],
  ["n=", "n=" + "a".repeat(81)],
  ...["0", "-1", "01", "1.2", "NaN", "253402300800", ""].map((x) => [
    "1893456120",
    x,
  ]),
])("rejects %s replaced by %s", (key, value) => {
  expect(() => parsePairingInput(ca.uri.replace(key, value))).toThrow();
});
it("enforces mode and canonical pin", () => {
  for (const uri of [
    spki.uri.replace("t=spki", "t=ca"),
    spki.uri.replace(/&p=[^&]+/, ""),
    spki.uri.replace("p=AA", "p="),
  ])
    expect(() => parsePairingInput(uri)).toThrow();
});
