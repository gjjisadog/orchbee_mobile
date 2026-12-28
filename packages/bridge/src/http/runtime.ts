import { readFileSync, writeFileSync, renameSync, existsSync } from "node:fs";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { z } from "zod";
import {
  PairingPayloadV2,
  DeviceScope,
  TlsMode,
} from "@orchbee-mobile/protocol";

export const Runtime = z.strictObject({
  origin: PairingPayloadV2.shape.origin,
  tlsMode: TlsMode,
  hostLabel: PairingPayloadV2.shape.hostLabel,
  maxScopes: DeviceScope.array(),
});
export type Runtime = z.infer<typeof Runtime>;
export function writeRuntime(dir: string, runtime: Runtime) {
  const tmp = join(dir, randomUUID());
  writeFileSync(tmp, JSON.stringify(Runtime.parse(runtime)), {
    mode: 0o600,
    flag: "wx",
  });
  renameSync(tmp, join(dir, "runtime.json"));
}
export function readRuntime(dir: string) {
  const file = join(dir, "runtime.json");
  if (existsSync(file))
    return Runtime.parse(JSON.parse(readFileSync(file, "utf8")));
}
