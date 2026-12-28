import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import {
  mkdtempSync,
  rmSync,
  lstatSync,
  readdirSync,
  unlinkSync,
  rmdirSync,
} from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join } from "node:path";
import { stripVTControlCharacters } from "node:util";
import { it, expect } from "vitest";
import { SnapshotResponse } from "@orchbee-mobile/protocol";
import { Runner, serve } from "../src/index.js";
import { connect, http, pair, type Bridge } from "./gateway-client.js";

it.runIf(process.env.ORCHBEE_E2E === "1")(
  "isolated Orchbee dual observation, shell input and control handoff",
  async () => {
    const name = "orchbee-mobile-e2e-" + randomBytes(4).toString("hex");
    const dataDir = mkdtempSync(join(tmpdir(), "mobile-"));
    const env = Object.fromEntries(
      Object.entries(process.env).filter(([k]) => !k.startsWith("ORCHBEE_")),
    );
    const bin = execFileSync("/usr/bin/which", ["orchbee"], {
      encoding: "utf8",
    }).trim();
    const cli = (...args: string[]) =>
      execFileSync(bin, args, {
        env,
        encoding: "utf8",
        stdio: "pipe",
        timeout: 30000,
      });
    const session = (...args: string[]) => cli("--session", name, ...args);
    function confirm(action: "stop" | "delete") {
      const args =
        action === "stop"
          ? ["--session", name, "server", "stop"]
          : ["session", "delete", name];
      try {
        cli(...args, "--confirm");
        return;
      } catch (e) {
        if (!String(e).includes("release build does not accept")) throw e;
      }
      // Release builds prompt on the controlling tty. Only match this test's exact random name.
      execFileSync(
        "/usr/bin/expect",
        [
          "-c",
          `
 set timeout 65
 spawn -noecho $env(TEST_BIN) ${args.join(" ")}
 expect {
   -exact "Type the Session name ${name} to ${action} it:" {send "${name}\\r"}
   timeout {exit 1}
   eof {exit 1}
 }
 expect eof
 exit [lindex [wait] 3]
 `,
        ],
        { env: { ...env, TEST_BIN: bin }, timeout: 70000, stdio: "pipe" },
      );
    }
    function destroy() {
      confirm("stop");
      try {
        confirm("delete");
      } catch (e) {
        // beta.37 refuses deletion with empty host lock files left by a clean stop.
        const row = JSON.parse(
          cli("session", "list", "--format", "json"),
        ).result.sessions.find((r: { name: string }) => r.name === name);
        const runtime = join(
            homedir(),
            ".orchbee",
            "internal",
            "runtime",
            name,
          ),
          host = join(runtime, "host");
        if (
          row?.state !== "stopped" ||
          row.runtimeDirectory.path !== runtime ||
          !lstatSync(runtime).isDirectory() ||
          !lstatSync(host).isDirectory()
        )
          throw e;
        for (const file of readdirSync(host)) {
          const path = join(host, file),
            stat = lstatSync(path);
          if (
            !/^[a-f0-9]{32}\.l$/.test(file) ||
            !stat.isFile() ||
            stat.size !== 0
          )
            throw e;
          unlinkSync(path);
        }
        rmdirSync(host);
        confirm("delete");
      }
    }
    let b: Bridge | undefined,
      created = false;
    try {
      cli("session", "create", name);
      created = true;
      session("server", "start");
      session("workspace", "create", "--label", "MobileTest", "--no-focus");
      b = await serve(new Runner(bin, name), {
        dataDir,
        port: 0,
        maxScopes: ["read", "write"],
      });
      const aDevice = await pair(b),
        bDevice = await pair(b);
      const s = SnapshotResponse.parse(
        (await http(b, "snapshot", undefined, aDevice.token)).json,
      ).data;
      const node = s.workspaces.find((w) => w.label === "MobileTest")!.tabs[0]!
        .root;
      if (node.kind !== "panel") throw Error();
      const terminalId = node.terminals[0]!.terminalId;
      const a = await connect(b, aDevice.token),
        other = await connect(b, bDevice.token);
      expect(a.hello.sessionId).toBe(s.sessionId);
      await a.send({
        type: "events.sub",
        sessionId: s.sessionId,
        after: s.cursor,
      });
      const sid = "s",
        sub = { type: "term.sub", sid, terminalId, cols: 120, rows: 40 };
      await a.send(sub);
      const baseline = (await a.wait("term.frame")).screen;
      await other.send({ ...sub, cols: 101, rows: 33 });
      const second = (await other.wait("term.frame")).screen;
      expect([second.sourceWidth, second.sourceHeight]).toEqual([
        baseline.sourceWidth,
        baseline.sourceHeight,
      ]);
      expect([second.width, second.height]).toEqual([101, 33]);
      const acquire = { type: "term.acquire", sid, takeover: false };
      const lease = await a.send(acquire);
      await other.send(acquire, "BUSY");
      const marker = "ORCHBEE_MOBILE_E2E_OK";
      await a.send({
        type: "term.input",
        sid,
        lease,
        n: "1",
        text: "echo " + marker,
      });
      await a.send({ type: "term.key", sid, lease, n: "2", key: "enter" });
      await other.wait(
        "term.frame",
        (m) =>
          stripVTControlCharacters(
            Buffer.from(m.screen.bytes, "base64").toString(),
          ).split(marker).length >= 3,
      );
      await a.send({ type: "term.release", sid });
      expect(await other.send(acquire)).toBeTruthy();
      await other.send({ type: "term.release", sid });
    } finally {
      try {
        await b?.stop();
      } finally {
        try {
          if (created) destroy();
        } finally {
          rmSync(dataDir, { recursive: true, force: true });
        }
        expect(cli("session", "list")).not.toContain(name);
        expect(
          execFileSync("/bin/ps", ["-axo", "command"], {
            encoding: "utf8",
          }).includes(name),
        ).toBe(false);
      }
    }
  },
  90000,
);
