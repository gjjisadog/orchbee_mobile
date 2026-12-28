import { parseArgs } from "node:util";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { lstatSync, readFileSync, realpathSync, unlinkSync } from "node:fs";
import { join } from "node:path";
import { homedir } from "node:os";

const { values: v } = parseArgs({
  options: { "dry-run": { type: "boolean" } },
});
const unit = "orchbee-mobile-bridge.service";
const path = join(homedir(), ".config/systemd/user", unit);
const stat = lstatSync(path, { throwIfNoEntry: false });
if (stat) {
  if (
    !stat.isFile() ||
    stat.uid !== process.getuid() ||
    realpathSync(path) !== path
  )
    throw Error("Unexpected unit file");
  const text = readFileSync(path, "utf8");
  const body = text.slice(text.indexOf("\n") + 1);
  if (
    !body.includes('/packages/bridge/dist/bin/orchbee-bridge.js" "up"') ||
    text !==
      "# orchbee-mobile-bridge " +
        createHash("sha256").update(body).digest("hex") +
        "\n" +
        body
  )
    throw Error("Refusing to remove a modified or unrecognized unit");
  console.log("Remove", path);
  if (!v["dry-run"]) {
    if (process.platform !== "linux") throw Error("Linux user services only");
    const run = (...args) =>
      execFileSync("systemctl", ["--user", ...args], { stdio: "inherit" });
    run("disable", "--now", unit);
    if (readFileSync(path, "utf8") !== text) throw Error("Unit changed");
    unlinkSync(path);
    run("daemon-reload");
  }
}
console.log("Bridge data retained");
