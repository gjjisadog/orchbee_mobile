import {
  UpstreamFailureV1,
  UpstreamTerminalSendV1,
  type DeliveryState,
} from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { z } from "zod";
export const id = z.string().regex(/^[a-f0-9]{32}$/);
export function input<T>(schema: z.ZodType<T>, data: unknown): T {
  const parsed = schema.safeParse(data);
  if (!parsed.success) throw new BridgeError("BAD_REQUEST");
  return parsed.data;
}
export function receipt(r: UpstreamTerminalSendV1["result"]): DeliveryState {
  if (r.inputStatus === "unknown") return "unknown";
  if (r.inputStatus === "accepted" && r.recordsAccepted === r.records)
    return "accepted";
  return r.recordsAccepted ? "partial" : "none";
}
export function checkReceipt(
  r: UpstreamTerminalSendV1["result"],
  terminalId?: string,
) {
  if (terminalId && r.terminalId !== terminalId)
    throw new BridgeError("PROTOCOL_ERROR", "unknown");
  const delivery = receipt(r);
  if (delivery !== "accepted")
    throw new BridgeError(
      delivery === "partial"
        ? "PARTIAL"
        : delivery === "unknown"
          ? "UNKNOWN"
          : "CONFLICT",
      delivery,
    );
}
export function upstream<T>(
  schema: z.ZodType<T>,
  data: unknown,
  write = false,
): T {
  const parsed = schema.safeParse(data);
  if (parsed.success) return parsed.data;
  const error = UpstreamFailureV1.safeParse(data);
  if (!error.success)
    throw new BridgeError("PROTOCOL_ERROR", write ? "unknown" : "none");
  const { kind, details } = error.data.failure;
  const submission = UpstreamTerminalSendV1.safeParse(details?.submission);
  if (submission.success) {
    checkReceipt(submission.data.result);
    throw new BridgeError("UNKNOWN", "accepted");
  }
  switch (kind) {
    case "denied":
      throw new BridgeError("FORBIDDEN");
    case "not-found":
      throw new BridgeError("NOT_FOUND");
    case "rejected":
    case "check-failed":
    case "ambiguous":
      throw new BridgeError("CONFLICT");
    case "invalid-usage":
    case "invalid-identifier":
      throw new BridgeError("BAD_REQUEST");
    case "connection-capacity":
      throw new BridgeError("BUSY");
    case "incompatible":
    case "protocol-invalid":
      throw new BridgeError("PROTOCOL_ERROR", write ? "unknown" : "none");
    case "output-too-large":
      throw new BridgeError("PAYLOAD_TOO_LARGE", write ? "unknown" : "none");
    case "timeout":
      throw new BridgeError("UPSTREAM_TIMEOUT", write ? "unknown" : "none");
    default:
      throw new BridgeError(
        write ? "UNKNOWN" : "UPSTREAM_UNAVAILABLE",
        write ? "unknown" : "none",
      );
  }
}
