import { accessSync, constants, realpathSync, statSync } from "node:fs";
import { opendir } from "node:fs/promises";
import { delimiter, isAbsolute, join } from "node:path";
import { toUSVString } from "node:util";
import { Script, createContext } from "node:vm";
import type { SearchResponseV1, SearchMatchV1 } from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { capture } from "./command.js";
import { load } from "./files.js";
import { resolvePath, checkPath } from "./sandbox.js";

function scanLines(
  text: string,
  expr: RegExp,
  remaining: number,
  filename: boolean,
) {
  const matches: SearchMatchV1[] = [];
  let line = 0;
  for (const value of text.split(/\r?\n/)) {
    line++;
    for (const m of value.matchAll(expr)) {
      const start = Math.max(0, m.index - 120);
      const preview = toUSVString(
        value.slice(start, start + 400).replaceAll("\r", ""),
      );
      matches.push({
        line,
        column: m.index + 1,
        endColumn: m.index + m[0].length + 1,
        preview,
      });
      if (matches.length >= remaining || filename) return matches;
    }
  }
  return matches;
}
function findRg() {
  for (const file of [
    "/Applications/Orchbee.app/Contents/Resources/cohort/rg",
    ...(process.env.PATH ?? "").split(delimiter).map((d) => join(d, "rg")),
  ]) {
    if (!isAbsolute(file)) continue;
    try {
      accessSync(file, constants.X_OK);
      return file;
    } catch {}
  }
}
async function* walk(
  root: string,
  dir = "",
  deadline: number,
): AsyncGenerator<string> {
  const folder = await opendir(resolvePath(root, dir));
  for await (const entry of folder) {
    if (Date.now() > deadline) throw new BridgeError("UPSTREAM_TIMEOUT");
    if (
      entry.isSymbolicLink() ||
      [".git", "node_modules"].includes(entry.name.toLowerCase())
    )
      continue;
    const path = dir ? dir + "/" + entry.name : entry.name;
    try {
      checkPath(path);
    } catch {
      continue;
    }
    if (entry.isDirectory()) yield* walk(root, path, deadline);
    else if (entry.isFile()) yield path;
  }
}
type Options = {
  mode?: "content" | "filename";
  caseSensitive?: boolean;
  regex?: boolean;
  limit?: number;
  rg?: string | null;
};
export async function search(
  root: string,
  query: string,
  {
    mode = "content",
    caseSensitive = false,
    regex = false,
    limit = 100,
    rg = findRg(),
  }: Options = {},
): Promise<Omit<SearchResponseV1, "workspaceId">> {
  if (
    !query ||
    query.length > 1024 ||
    /[\0\r\n]/.test(query) ||
    !Number.isInteger(limit) ||
    limit < 1 ||
    limit > 200
  )
    throw new BridgeError("BAD_REQUEST");
  root = realpathSync.native(root);
  const deadline = Date.now() + 5000,
    filename = mode === "filename";
  const result: Omit<SearchResponseV1, "workspaceId"> = {
    query,
    mode,
    groups: [],
    totalMatches: 0,
    truncated: false,
  };
  const pattern = regex ? query : query.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  let expr: RegExp;
  try {
    expr = new RegExp(pattern, caseSensitive ? "gu" : "giu");
  } catch {
    throw new BridgeError("BAD_REQUEST");
  }
  // Bound regex execution even without ripgrep. The query is always data.
  const context = regex
    ? createContext({ scanLines, expr, filename })
    : undefined;
  const scan = regex
    ? new Script("scanLines(text, expr, remaining, filename)")
    : undefined;
  let paths: AsyncIterable<string> | string[] = walk(root, "", deadline);
  if (rg) {
    const args = [
      "--no-config",
      "--hidden",
      "--no-ignore",
      "--no-follow",
      "--max-filesize",
      "512K",
      "--glob",
      "!.git",
      "--glob",
      "!node_modules",
      "--null",
      "--sort",
      "path",
      ...(filename
        ? ["--files", "--", "."]
        : [
            "--files-with-matches",
            ...(caseSensitive ? [] : ["-i"]),
            ...(regex ? [] : ["-F"]),
            "--",
            query,
            ".",
          ]),
    ];
    const found = await capture(rg, args, root, 4 * 1024 * 1024);
    if (found.code !== 0 && found.code !== 1 && !found.truncated)
      throw new BridgeError("BAD_REQUEST");
    paths = found.bytes
      .toString()
      .split("\0")
      .slice(0, -1)
      .map((path) => path.replace(/^\.\//, ""));
    result.truncated = found.truncated;
  }
  for await (const path of paths) {
    if (Date.now() > deadline) throw new BridgeError("UPSTREAM_TIMEOUT");
    let text: string;
    try {
      if (!rg && statSync(resolvePath(root, path)).size > 512 * 1024) continue;
      const file = load(root, path, 512 * 1024);
      if (
        file.binary ||
        file.truncated ||
        file.text === null ||
        file.text.includes("\0")
      )
        continue;
      text = filename ? path : file.text;
    } catch {
      continue;
    }
    const remaining = limit - result.totalMatches + 1;
    let matches: SearchMatchV1[];
    if (context && scan) {
      Object.assign(context, { text, remaining });
      try {
        matches = scan.runInContext(context, {
          timeout: Math.max(1, Math.min(200, deadline - Date.now())),
        });
      } catch {
        throw new BridgeError("UPSTREAM_TIMEOUT");
      }
    } else matches = scanLines(text, expr, remaining, filename);
    if (!matches.length) continue;
    const overflow = result.totalMatches + matches.length > limit;
    if (overflow) matches.pop();
    if (matches.length) result.groups.push({ path, matches });
    result.totalMatches += matches.length;
    if (overflow) {
      result.truncated = true;
      break;
    }
  }
  return result;
}
