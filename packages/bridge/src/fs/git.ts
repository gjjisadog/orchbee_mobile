import { join } from "node:path";
import { lstatSync, realpathSync } from "node:fs";
import type {
  GitStatusResponseV1,
  GitDiffResponseV1,
  GitFileChangeV1,
  GitCode,
} from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { capture } from "./command.js";
import { checkPath, resolvePath, forbidden, missing } from "./sandbox.js";
import { decode, MAX_BYTES } from "./files.js";

const git = (root: string, args: string[], limit = 4 * 1024 * 1024) =>
  capture(
    "git",
    [
      "-C",
      root,
      "--literal-pathspecs",
      "-c",
      "core.fsmonitor=false",
      "-c",
      "core.hooksPath=/dev/null",
      "-c",
      "color.ui=false",
      ...args,
    ],
    root,
    limit,
  );
const diff = [
  "diff",
  "--no-ext-diff",
  "--no-textconv",
  "--ignore-submodules=all",
  "--relative",
  "--src-prefix=a/",
  "--dst-prefix=b/",
];
async function repository(root: string) {
  if (
    lstatSync(join(root, ".git"), { throwIfNoEntry: false })?.isSymbolicLink()
  )
    forbidden();
  const prefix = await git(root, [
    "rev-parse",
    "--show-prefix",
    "--is-inside-work-tree",
  ]);
  if (prefix.code !== 0 || !prefix.bytes.toString().endsWith("\ntrue\n"))
    return null;
  // A clean filter can execute a repository-configured command even on status.
  const filters = await git(root, [
    "config",
    "--name-only",
    "--get-regexp",
    "^filter\\..*\\.(clean|process)$",
  ]);
  if (filters.code !== 1) forbidden();
  return prefix.bytes.toString().slice(0, -"\ntrue\n".length);
}
function records(bytes: Buffer) {
  const rows = bytes.toString().split("\0");
  rows.pop();
  return rows;
}
async function stats(root: string, staged: boolean) {
  const result = await git(root, [
    ...diff,
    ...(staged ? ["--cached"] : []),
    "--numstat",
    "-z",
    "--",
    ".",
  ]);
  const rows = records(result.bytes),
    map = new Map<string, { additions: number; deletions: number }>();
  for (let i = 0; i < rows.length; i++) {
    const m = /^(\d+|-)\t(\d+|-)\t(.*)$/s.exec(rows[i]!);
    if (!m) continue;
    const path = m[3] || rows[(i += 2)];
    if (path && m[1] !== "-" && m[2] !== "-")
      map.set(path, { additions: Number(m[1]), deletions: Number(m[2]) });
  }
  return map;
}
function statusCode(code: string): GitCode {
  switch (code) {
    case "A":
    case "D":
    case "R":
    case "U":
    case "?":
      return code;
    case "C":
      return "A";
    default:
      return "M";
  }
}
export async function gitStatus(
  root: string,
  withStats = true,
): Promise<Omit<GitStatusResponseV1, "workspaceId">> {
  root = realpathSync.native(root);
  const prefix = await repository(root);
  const result: Omit<GitStatusResponseV1, "workspaceId"> = {
    isRepo: prefix !== null,
    branch: null,
    head: null,
    ahead: 0,
    behind: 0,
    staged: [],
    unstaged: [],
    untracked: [],
    truncated: false,
  };
  if (prefix === null) return result;
  const status = await git(root, [
    "status",
    "--porcelain=v2",
    "--branch",
    "-uall",
    "--ignore-submodules=all",
    "-z",
    "--",
    ".",
  ]);
  if (status.code !== 0 && !status.truncated)
    throw new BridgeError("UPSTREAM_UNAVAILABLE");
  result.truncated = status.truncated;
  const rows = records(status.bytes);
  let count = 0;
  const local = (path: string) => {
    if (!path.startsWith(prefix)) forbidden();
    const rel = path.slice(prefix.length);
    resolvePath(root, rel, true);
    return rel;
  };
  for (let i = 0; i < rows.length; i++) {
    const row = rows[i]!;
    if (row.startsWith("# ")) {
      const [, key, value, behind] = row.split(" ");
      if (key === "branch.oid" && value && /^[\da-f]+$/.test(value))
        result.head = value.slice(0, 7);
      if (key === "branch.head" && value !== "(detached)")
        result.branch = value ?? null;
      if (key === "branch.ab") {
        result.ahead = Number(value);
        result.behind = -Number(behind);
      }
      continue;
    }
    const fields = row.split(" "),
      kind = fields[0];
    const original = kind === "2" ? rows[++i] : undefined;
    if (!["1", "2", "u", "?"].includes(kind!)) continue;
    const raw = fields
      .slice(kind === "?" ? 1 : kind === "u" ? 10 : kind === "2" ? 9 : 8)
      .join(" ");
    if (!raw) continue;
    let path: string, origPath: string | undefined;
    try {
      path = local(raw);
      origPath = original ? local(original) : undefined;
    } catch {
      continue;
    }
    function add(group: "staged" | "unstaged" | "untracked", code: string) {
      if (code === ".") return;
      if (++count > 500) {
        result.truncated = true;
        return;
      }
      const change: GitFileChangeV1 = {
        path,
        status: statusCode(code),
        staged: group === "staged",
      };
      if (origPath && (code === "R" || code === "C"))
        change.origPath = origPath;
      result[group].push(change);
    }
    if (kind === "?") add("untracked", "?");
    else if (kind === "u") add("unstaged", "U");
    else {
      add("staged", fields[1]![0]!);
      add("unstaged", fields[1]![1]!);
    }
    if (count > 500) break;
  }
  if (withStats)
    await Promise.all(
      [result.staged, result.unstaged].map(async (changes) => {
        if (!changes.length) return;
        const map = await stats(root, changes[0]!.staged);
        for (const change of changes)
          Object.assign(change, map.get(change.path));
      }),
    );
  return result;
}
export async function gitDiff(
  root: string,
  path: string,
  staged = false,
): Promise<Omit<GitDiffResponseV1, "workspaceId">> {
  root = realpathSync.native(root);
  checkPath(path);
  if (!path) throw new BridgeError("BAD_REQUEST");
  const file = resolvePath(root, path, true);
  const stat = lstatSync(file, { throwIfNoEntry: false });
  if (stat && !stat.isFile()) missing();
  if (file !== join(root, path)) forbidden();
  if ((await repository(root)) === null) missing();
  const args = [...diff, ...(staged ? ["--cached"] : []), "--", path];
  let result = await git(root, args, MAX_BYTES);
  if (!result.bytes.length && !staged && stat) {
    const untracked = await git(root, [
      "ls-files",
      "--others",
      "--exclude-standard",
      "-z",
      "--",
      path,
    ]);
    if (records(untracked.bytes).includes(path)) {
      result = await git(
        root,
        [...diff, "--no-index", "--", "/dev/null", path],
        MAX_BYTES,
      );
    }
  }
  if (!result.truncated && result.code !== 0 && result.code !== 1)
    throw new BridgeError("UPSTREAM_UNAVAILABLE");
  if (!stat && !result.bytes.length) missing();
  const text = decode(result.bytes, result.truncated);
  return {
    path,
    staged,
    binary: /^Binary files .* differ$/m.test(text),
    diff: text,
    truncated: result.truncated,
  };
}
