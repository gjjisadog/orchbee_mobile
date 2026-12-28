import { BridgeError } from "../error.js";
export function failure(e: unknown) {
  return e instanceof BridgeError
    ? e
    : new BridgeError("PROTOCOL_ERROR", "unknown");
}
export function audit(
  deviceId: string | undefined,
  action: string,
  status: number,
  start: number,
  code = "OK",
) {
  console.log(
    JSON.stringify({
      ts: new Date().toISOString(),
      deviceId: deviceId ?? null,
      action,
      status,
      code,
      durationMs: Date.now() - start,
    }),
  );
}
