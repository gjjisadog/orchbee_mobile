import {
  createHash,
  randomBytes,
  randomUUID,
  timingSafeEqual,
} from "node:crypto";
import {
  chmodSync,
  mkdirSync,
  openSync,
  closeSync,
  lstatSync,
  constants,
} from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import {
  DeviceScope,
  PairingQrV1,
  PairingPayloadV2,
  type PairRequest,
} from "@orchbee-mobile/protocol";
import { safeLabel } from "../session/projector.js";
import { BridgeError } from "../error.js";
import type { Runtime } from "./runtime.js";
import { loadTls, fingerprint, verifyHost } from "./tls.js";

export const digest = (s: string) =>
  createHash("sha256").update(s).digest("hex");
export type Device = { deviceId: string; scopes: DeviceScope[] };
export const defaultDir = () =>
  process.env.ORCHBEE_BRIDGE_DATA_DIR ??
  join(homedir(), ".orchbee-mobile-bridge");
export class Store {
  readonly db: DatabaseSync;
  constructor(readonly dir = defaultDir()) {
    mkdirSync(dir, { recursive: true, mode: 0o700 });
    const stat = lstatSync(dir);
    if (!stat.isDirectory() || stat.uid !== process.getuid!())
      throw Error("Invalid data directory");
    chmodSync(dir, 0o700);
    const file = join(dir, "bridge.sqlite");
    closeSync(
      openSync(
        file,
        constants.O_CREAT | constants.O_WRONLY | constants.O_NOFOLLOW,
        0o600,
      ),
    );
    chmodSync(file, 0o600);
    this.db = new DatabaseSync(file);
    this.db.exec(`PRAGMA busy_timeout=3000;
 CREATE TABLE IF NOT EXISTS devices(deviceId TEXT PRIMARY KEY, deviceName TEXT, hash TEXT, scopes TEXT, createdAt TEXT, expiresAt TEXT, revokedAt TEXT);
 CREATE TABLE IF NOT EXISTS codes(hash TEXT PRIMARY KEY, scopes TEXT, expires INTEGER);
 CREATE TABLE IF NOT EXISTS config(origin TEXT);
 CREATE TABLE IF NOT EXISTS writes(id TEXT PRIMARY KEY, hash TEXT, expires INTEGER, result TEXT);`);
  }
  setOrigin(origin: string) {
    this.db
      .prepare("INSERT OR REPLACE INTO config(rowid,origin) VALUES(1,?)")
      .run(origin);
  }
  issue(
    cert: Buffer,
    scopes: DeviceScope[] = ["read"],
    origin = this.db.prepare("SELECT origin FROM config").get()?.origin,
  ) {
    return PairingQrV1.parse(
      this.issueV2(
        { origin: String(origin), tlsMode: "spki", maxScopes: scopes },
        scopes,
        cert,
      ).legacy,
    );
  }
  issueV2(runtime: Runtime, scopes: DeviceScope[], cert?: Buffer) {
    const { origin, tlsMode, hostLabel } = runtime;
    if (tlsMode === "spki") {
      cert ??= loadTls(this.dir).cert;
      verifyHost(cert, new URL(origin).hostname.replace(/^\[|\]$/g, ""));
    }
    const qr = PairingPayloadV2.parse({
      v: 2,
      origin,
      tlsMode,
      ...(hostLabel ? { hostLabel } : {}),
      ...(cert ? { spkiSha256: fingerprint(cert) } : {}),
      code: randomBytes(16).toString("base64url"),
      expiresAt: new Date(Date.now() + 120000).toISOString(),
    });
    this.db.prepare("DELETE FROM codes WHERE expires<=?").run(Date.now());
    this.db
      .prepare("INSERT INTO codes VALUES(?,?,?)")
      .run(digest(qr.code), JSON.stringify(scopes), Date.parse(qr.expiresAt));
    return {
      qr,
      legacy:
        tlsMode === "spki"
          ? {
              v: 1,
              origin,
              code: qr.code,
              expiresAt: qr.expiresAt,
              spkiSha256: qr.spkiSha256,
            }
          : undefined,
    };
  }
  exchange({ code, deviceName }: PairRequest, max: DeviceScope[]) {
    const row = this.db
      .prepare("DELETE FROM codes WHERE hash=? AND expires>? RETURNING scopes")
      .get(digest(code), Date.now());
    if (!row) throw new BridgeError("UNAUTHORIZED");
    const deviceId = randomUUID(),
      token = randomBytes(32).toString("base64url"),
      expiresAt = new Date(Date.now() + 90 * 86400000).toISOString();
    const scopes = DeviceScope.array()
      .parse(JSON.parse(String(row.scopes)))
      .filter((s) => max.includes(s));
    this.db
      .prepare("INSERT INTO devices VALUES(?,?,?,?,?,?,NULL)")
      .run(
        deviceId,
        safeLabel(deviceName) ?? "Device",
        digest(token),
        JSON.stringify(scopes),
        new Date().toISOString(),
        expiresAt,
      );
    return { deviceId, token, expiresAt, scopes };
  }
  authenticate(token: string, max: DeviceScope[]): Device {
    const hash = Buffer.from(digest(token), "hex");
    const row = this.db
      .prepare(
        "SELECT deviceId,hash,scopes FROM devices WHERE revokedAt IS NULL AND expiresAt>?",
      )
      .all(new Date().toISOString())
      .find((d) => timingSafeEqual(hash, Buffer.from(String(d.hash), "hex")));
    if (!row) throw new BridgeError("UNAUTHORIZED");
    return {
      deviceId: String(row.deviceId),
      scopes: DeviceScope.array()
        .parse(JSON.parse(String(row.scopes)))
        .filter((s) => max.includes(s)),
    };
  }
  active(id: string) {
    return !!this.db
      .prepare(
        "SELECT 1 FROM devices WHERE deviceId=? AND revokedAt IS NULL AND expiresAt>?",
      )
      .get(id, new Date().toISOString());
  }
  revoke(id: string) {
    if (
      !this.db
        .prepare(
          "UPDATE devices SET revokedAt=coalesce(revokedAt,?) WHERE deviceId=?",
        )
        .run(new Date().toISOString(), id).changes
    )
      throw new BridgeError("NOT_FOUND");
  }
  list() {
    return this.db
      .prepare(
        "SELECT deviceId,deviceName,scopes,createdAt,expiresAt,revokedAt FROM devices",
      )
      .all()
      .map((d) => ({ ...d, scopes: JSON.parse(String(d.scopes)) }));
  }
}
