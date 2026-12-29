import {
  opendirSync,
  statSync,
  openSync,
  constants,
  closeSync,
  fstatSync,
  readSync,
} from "node:fs";
import { extname } from "node:path";
import type {
  FileEntryV1,
  FileContentResponseV1,
} from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { forbidden, fsError, missing, resolvePath } from "./sandbox.js";

export const MAX_BYTES = 262144;
export function decode(bytes: Buffer, truncated: boolean) {
  return new TextDecoder().decode(bytes, { stream: truncated });
}
export function listFiles(root: string, path = "") {
  const entries: FileEntryV1[] = [];
  try {
    const dir = opendirSync(resolvePath(root, path));
    try {
      for (let item; (item = dir.readSync());) {
        const name = item.name,
          child = path ? path + "/" + name : name;
        if (name.toLowerCase() === ".git") continue;
        try {
          const stat = statSync(resolvePath(root, child));
          if (!stat.isFile() && !stat.isDirectory()) continue;
          entries.push({
            name,
            path: child,
            kind: stat.isDirectory() ? "dir" : "file",
            size: stat.isDirectory() ? null : stat.size,
          });
        } catch {
          continue;
        }
      }
    } finally {
      dir.closeSync();
    }
  } catch (e) {
    fsError(e);
  }
  entries.sort((a, b) =>
    a.kind === b.kind ? (a.name < b.name ? -1 : 1) : a.kind === "dir" ? -1 : 1,
  );
  return {
    path,
    entries: entries.slice(0, 500),
    truncated: entries.length > 500,
  };
}
const languages = new Set(
  "ts tsx js jsx kt java py rs go md json yaml toml sh xml css html c cpp h hpp rb swift sql vue php".split(
    " ",
  ),
);
export function readFile(
  root: string,
  path: string,
  maxBytes = MAX_BYTES,
): Omit<FileContentResponseV1, "workspaceId"> {
  if (!Number.isInteger(maxBytes) || maxBytes <= 0)
    throw new BridgeError("BAD_REQUEST");
  return load(root, path, Math.min(MAX_BYTES, maxBytes));
}
export function load(root: string, path: string, cap: number) {
  try {
    const file = resolvePath(root, path);
    if (!statSync(file).isFile()) missing();
    const fd = openSync(
      file,
      constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK,
    );
    try {
      const stat = fstatSync(fd),
        verified = statSync(resolvePath(root, path));
      if (
        !stat.isFile() ||
        verified.dev !== stat.dev ||
        verified.ino !== stat.ino
      )
        forbidden();
      const bytes = Buffer.alloc(Math.min(stat.size, Math.max(cap, 8192)));
      let end = 0;
      while (end < bytes.length) {
        const n = readSync(fd, bytes, end, bytes.length - end, null);
        if (!n) break;
        end += n;
      }
      const binary = bytes.subarray(0, Math.min(end, 8192)).includes(0),
        truncated = stat.size > cap;
      const text = binary
        ? null
        : decode(bytes.subarray(0, Math.min(end, cap)), truncated);
      const ext = extname(path).slice(1).toLowerCase();
      return {
        path,
        binary,
        size: stat.size,
        text,
        lineCount: text
          ? text.split("\n").length - Number(text.endsWith("\n"))
          : 0,
        truncated,
        language: binary
          ? null
          : ext === "yml"
            ? "yaml"
            : languages.has(ext)
              ? ext
              : null,
      };
    } finally {
      closeSync(fd);
    }
  } catch (e) {
    fsError(e);
  }
}
