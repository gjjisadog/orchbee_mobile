import { z } from "zod";
import * as p from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import { input } from "../cli/results.js";
import { checkPath } from "./sandbox.js";
import { listFiles, readFile, MAX_BYTES } from "./files.js";
import { gitStatus, gitDiff } from "./git.js";
import { search } from "./search.js";

const flag = z
  .enum(["true", "false", "1", "0"])
  .transform((s) => s === "true" || s === "1")
  .default(false);
const number = (max: number) =>
  z
    .string()
    .regex(/^[1-9]\d*$/)
    .transform(Number)
    .pipe(z.int().max(max));
const file = z.string().min(1);
export async function explorer(
  root: string,
  workspaceId: string,
  action: string,
  query = "",
) {
  const fields: Record<string, string> = Object.create(null);
  for (const [key, value] of new URLSearchParams(query)) {
    if (key in fields) throw new BridgeError("BAD_REQUEST");
    fields[key] = value;
  }
  if (fields.path !== undefined) checkPath(fields.path);
  switch (action) {
    case "files": {
      const { path } = input(
        z.strictObject({ path: z.string().default("") }),
        fields,
      );
      const list = listFiles(root, path);
      const status = await gitStatus(root, false).catch(() => null);
      if (status) {
        const codes = new Map(
          [...status.staged, ...status.unstaged, ...status.untracked].map(
            (c) => [c.path, c.status],
          ),
        );
        for (const entry of list.entries)
          entry.gitStatus = codes.get(entry.path) ?? null;
      }
      return p.FileListResponseV1.parse({ workspaceId, ...list });
    }
    case "file": {
      const { path, maxBytes } = input(
        z.strictObject({
          path: file,
          maxBytes: number(MAX_BYTES).default(MAX_BYTES),
        }),
        fields,
      );
      return p.FileContentResponseV1.parse({
        workspaceId,
        ...readFile(root, path, maxBytes),
      });
    }
    case "search": {
      const { q, ...opts } = input(
        z.strictObject({
          q: z.string().min(1).max(1024),
          mode: p.SearchResponseV1.shape.mode.default("content"),
          caseSensitive: flag,
          regex: flag,
          limit: number(200).default(100),
        }),
        fields,
      );
      return p.SearchResponseV1.parse({
        workspaceId,
        ...(await search(root, q, opts)),
      });
    }
    case "git/status":
      input(z.strictObject({}), fields);
      return p.GitStatusResponseV1.parse({
        workspaceId,
        ...(await gitStatus(root)),
      });
    case "git/diff": {
      const { path, staged } = input(
        z.strictObject({ path: file, staged: flag }),
        fields,
      );
      return p.GitDiffResponseV1.parse({
        workspaceId,
        ...(await gitDiff(root, path, staged)),
      });
    }
    default:
      throw new BridgeError("NOT_FOUND");
  }
}
