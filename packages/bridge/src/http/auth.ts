import type { IncomingMessage } from "node:http";
import type { DeviceScope } from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import type { Device, Store } from "./store.js";

export class Auth {
  private attempts = new Map<string, number[]>();
  constructor(
    readonly store: Store,
    private max: DeviceScope[] = ["read"],
  ) {}
  device(req: IncomingMessage) {
    const token = /^Bearer ([\w-]{43})$/.exec(
      req.headers.authorization ?? "",
    )?.[1];
    if (!token) throw new BridgeError("UNAUTHORIZED");
    return this.store.authenticate(token, this.max);
  }
  pair(ip: string) {
    const now = Date.now();
    for (const [key, v] of this.attempts)
      if (v.at(-1)! <= now - 60000) this.attempts.delete(key);
    const times = (this.attempts.get(ip) ?? []).filter((t) => t > now - 60000);
    if (times.length >= 5) throw new BridgeError("RATE_LIMITED");
    this.attempts.set(ip, [...times, now]);
    return this.max;
  }
  check(d: Device, scope?: DeviceScope) {
    if (scope && !d.scopes.includes(scope)) throw new BridgeError("FORBIDDEN");
    if (!this.store.active(d.deviceId)) throw new BridgeError("UNAUTHORIZED");
  }
}
