import { lstatSync, realpathSync, statSync } from "node:fs";
import { join, isAbsolute, relative, sep } from "node:path";
import { RelPathSchema } from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
import type { Workbench } from "../session/projector.js";

export function forbidden(): never {
  throw new BridgeError("FORBIDDEN");
}
export function missing(): never {
  throw new BridgeError("NOT_FOUND");
}
export function fsError(e: unknown): never {
  if (e instanceof BridgeError) throw e;
  if (["ENOENT", "ENOTDIR"].includes((e as NodeJS.ErrnoException).code ?? ""))
    missing();
  forbidden();
}
export function workspaceRoot(
  { navigation: n }: Workbench,
  workspaceId: string,
) {
  const workspace = n.workspaces.find((w) => w.workspaceId === workspaceId);
  if (!workspace) missing();
  const primary = n.directories.find(
    (d) => d.directoryId === workspace.primaryDirectoryId,
  );
  const path = workspace.terminalDirectory || primary?.path;
  if (!path || !isAbsolute(path) || (workspace.primaryDirectoryId && !primary))
    missing();
  if (
    n.directories.some(
      (d) =>
        (d.path === path || d === primary) &&
        ((d.machine && d.machine !== "local") ||
          (primary && d.workerId !== primary.workerId)),
    )
  )
    missing();
  try {
    const root = realpathSync.native(path);
    if (!statSync(root).isDirectory()) missing();
    return root;
  } catch {
    missing();
  }
}
export function checkPath(path: string) {
  if (
    !RelPathSchema.safeParse(path).success ||
    path.split("/").some((s) => s.toLowerCase() === ".git")
  )
    forbidden();
}
export function resolvePath(root: string, path: string, allowMissing = false) {
  checkPath(path);
  try {
    const base = realpathSync.native(root);
    let current = base;
    for (const part of path ? path.split("/") : []) {
      const next = join(current, part);
      const stat = lstatSync(next, { throwIfNoEntry: false });
      if (!stat) {
        if (!allowMissing) missing();
        current = next;
        continue;
      }
      if (stat.isSymbolicLink()) {
        try {
          current = realpathSync.native(next);
        } catch {
          forbidden();
        }
      } else current = realpathSync.native(next);
      const rel = relative(base, current);
      if (rel === ".." || rel.startsWith(".." + sep) || isAbsolute(rel))
        forbidden();
      checkPath(rel);
    }
    return current;
  } catch (e) {
    fsError(e);
  }
}
