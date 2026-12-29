import { spawn } from "node:child_process";
import { BridgeError } from "../error.js";

export function capture(
  bin: string,
  args: string[],
  cwd: string,
  limit: number,
) {
  return new Promise<{
    bytes: Buffer;
    truncated: boolean;
    code: number | null;
  }>((resolve, reject) => {
    const child = spawn(bin, args, {
      cwd,
      shell: false,
      stdio: ["ignore", "pipe", "ignore"],
      env: {
        PATH: process.env.PATH,
        LC_ALL: "C",
        GIT_CONFIG_NOSYSTEM: "1",
        GIT_CONFIG_GLOBAL: "/dev/null",
        GIT_TERMINAL_PROMPT: "0",
        GIT_OPTIONAL_LOCKS: "0",
        GIT_NO_LAZY_FETCH: "1",
      },
    });
    const chunks: Buffer[] = [];
    let length = 0,
      truncated = false;
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      reject(new BridgeError("UPSTREAM_TIMEOUT"));
    }, 5000);
    child.stdout.on("data", (chunk: Buffer) => {
      if (truncated) return;
      chunks.push(chunk.subarray(0, limit - length));
      length += chunk.length;
      if (length > limit) {
        truncated = true;
        child.kill("SIGKILL");
      }
    });
    child.once("error", reject);
    child.once("close", (code) => {
      clearTimeout(timer);
      resolve({ bytes: Buffer.concat(chunks), code, truncated });
    });
  });
}
