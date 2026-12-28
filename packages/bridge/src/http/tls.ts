import { execFileSync } from "node:child_process";
import { createHash, randomUUID, X509Certificate } from "node:crypto";
import {
  existsSync,
  readFileSync,
  writeFileSync,
  linkSync,
  unlinkSync,
  chmodSync,
} from "node:fs";
import { join } from "node:path";
import { isIP } from "node:net";
import { checkServerIdentity, createSecureContext } from "node:tls";

export function fingerprint(cert: Buffer) {
  const spki = new X509Certificate(cert).publicKey.export({
    format: "der",
    type: "spki",
  });
  return createHash("sha256").update(spki).digest("base64");
}

export function loadTls(dir: string, host?: string) {
  const cp = join(dir, "cert.pem"),
    kp = join(dir, "key.pem");
  if (host && !existsSync(cp) && !existsSync(kp)) {
    if (!isIP(host) && !/^([a-z0-9-]+\.)*[a-z0-9-]+$/i.test(host))
      throw Error("Invalid SAN");
    const tmp = join(dir, randomUUID());
    writeFileSync(tmp, "", { mode: 0o600, flag: "wx" });
    try {
      const cert = execFileSync(
        "openssl",
        [
          "req",
          "-new",
          "-x509",
          "-nodes",
          "-newkey",
          "ec",
          "-pkeyopt",
          "ec_paramgen_curve:prime256v1",
          "-days",
          "365",
          "-keyout",
          tmp,
          "-config",
          "-",
        ],
        {
          input: `[req]
distinguished_name=dn
prompt=no
x509_extensions=ext
[dn]
CN=Orchbee Mobile
[ext]
subjectAltName=${isIP(host) ? "IP" : "DNS"}:${host},DNS:localhost
extendedKeyUsage=serverAuth
basicConstraints=critical,CA:FALSE
`,
          stdio: "pipe",
        },
      );
      writeFileSync(tmp + ".crt", cert, { mode: 0o600, flag: "wx" });
      linkSync(tmp, kp);
      linkSync(tmp + ".crt", cp);
    } finally {
      unlinkSync(tmp);
      if (existsSync(tmp + ".crt")) unlinkSync(tmp + ".crt");
    }
  }
  for (const file of [cp, kp]) chmodSync(file, 0o600);
  const cert = readFileSync(cp),
    key = readFileSync(kp);
  createSecureContext({ cert, key });
  if (host) verifyHost(cert, host);
  return { cert, key };
}
export function verifyHost(cert: Buffer, host: string) {
  const x = new X509Certificate(cert);
  if (
    checkServerIdentity(host, x.toLegacyObject()) ||
    Date.now() < Date.parse(x.validFrom) ||
    Date.now() >= Date.parse(x.validTo)
  )
    throw Error("Certificate mismatch or expired");
}
