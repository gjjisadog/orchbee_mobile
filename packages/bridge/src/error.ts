import type { DeliveryState, ErrorCode } from "@orchbee-mobile/protocol";

export class BridgeError extends Error {
  constructor(
    readonly code: ErrorCode,
    readonly delivery: DeliveryState = "none",
    readonly acceptedBytes?: number,
    readonly occupant?: { deviceId: string; sid: string },
  ) {
    super(code);
  }
  get retryable() {
    return (
      this.delivery === "none" &&
      ["UPSTREAM_UNAVAILABLE", "UPSTREAM_TIMEOUT"].includes(this.code)
    );
  }
  get status() {
    return (
      (
        {
          BAD_REQUEST: 400,
          UNAUTHORIZED: 401,
          FORBIDDEN: 403,
          NOT_FOUND: 404,
          CONFLICT: 409,
          BUSY: 409,
          STALE_WRITE: 409,
          PAYLOAD_TOO_LARGE: 413,
          RATE_LIMITED: 429,
          UPSTREAM_UNAVAILABLE: 503,
          UPSTREAM_TIMEOUT: 504,
        } as Partial<Record<ErrorCode, number>>
      )[this.code] ?? 502
    );
  }
}
