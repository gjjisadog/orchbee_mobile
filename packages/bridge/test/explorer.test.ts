import { execFileSync } from "node:child_process";
import {
  mkdtempSync,
  mkdirSync,
  rmSync,
  symlinkSync,
  writeFileSync,
  existsSync,
  realpathSync,
  unlinkSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { it, expect, beforeEach, afterEach, vi } from "vitest";
import * as p from "@orchbee-mobile/protocol";
import { serve } from "../src/index.js";
import { resolvePath, workspaceRoot } from "../src/fs/sandbox.js";
import { listFiles, readFile } from "../src/fs/files.js";
import { search } from "../src/fs/search.js";
import { gitStatus, gitDiff } from "../src/fs/git.js";
import { mock, opened, snapshot, id, place } from "./mock.js";
import { pair, http } from "./gateway-client.js";

let dir: string, root: string;
const file = (name: string, content: string | Buffer) =>
  writeFileSync(join(root, name), content);
function git(...args: string[]) {
  return execFileSync(
    "git",
    [
      "-C",
      root,
      "-c",
      "user.name=Test",
      "-c",
      "user.email=test@example.invalid",
      "-c",
      "commit.gpgSign=false",
      "-c",
      "core.hooksPath=/dev/null",
      ...args,
    ],
    {
      encoding: "utf8",
      stdio: "pipe",
      env: {
        PATH: process.env.PATH,
        GIT_CONFIG_NOSYSTEM: "1",
        GIT_CONFIG_GLOBAL: "/dev/null",
      },
    },
  ).trim();
}
beforeEach(() => {
  dir = realpathSync(mkdtempSync(join(tmpdir(), "explorer-")));
  root = join(dir, "work");
  mkdirSync(root);
  writeFileSync(join(dir, "secret"), "outside-token");
  symlinkSync("../secret", join(root, "escape"));
  symlinkSync("..", join(root, "external"));
});
afterEach(() => {
  vi.restoreAllMocks();
  rmSync(dir, { recursive: true, force: true });
});

it.each([
  "../secret",
  "/secret",
  "a\\b",
  "a\0b",
  "foo/./bar",
  ".git/config",
  "escape",
  "external/missing/leaf",
])("forbids %j even with missing targets", (path) => {
  expect(() => resolvePath(root, path, true)).toThrow("FORBIDDEN");
});
it("lists only internal targets, sorts directories first and truncates", () => {
  mkdirSync(join(root, "z"));
  mkdirSync(join(root, ".git"));
  file("a", "data");
  symlinkSync("a", join(root, "alias"));
  symlinkSync(".git", join(root, "hidden"));
  expect(listFiles(root).entries.map((e) => e.name)).toEqual([
    "z",
    "a",
    "alias",
  ]);
  expect(readFile(root, "alias").text).toBe("data");
  for (let i = 0; i < 501; i++) file("item" + i, "");
  const list = listFiles(root);
  expect(list.entries).toHaveLength(500);
  expect(list.truncated).toBe(true);
});
it("detects binary before small previews and truncates only at UTF-8 boundaries", () => {
  file("binary", "abcd\0text");
  expect(readFile(root, "binary", 2)).toMatchObject({
    binary: true,
    text: null,
    lineCount: 0,
  });
  file("large.kt", "a\n" + "界".repeat(150000));
  const preview = readFile(root, "large.kt", 500000);
  expect(preview).toMatchObject({
    truncated: true,
    lineCount: 2,
    language: "kt",
  });
  expect(preview.text).not.toContain("�");
  expect(Buffer.byteLength(preview.text!)).toBeLessThanOrEqual(262144);
  expect(readFile(root, "large.kt", 4).text).toBe("a\n");
});
for (const native of [true, false])
  it(
    "search respects case, options, limits, symlinks and binary exclusions " +
      (native ? "rg" : "node"),
    async () => {
      const rg = native
        ? existsSync("/Applications/Orchbee.app/Contents/Resources/cohort/rg")
          ? "/Applications/Orchbee.app/Contents/Resources/cohort/rg"
          : undefined
        : null;
      const opts = rg === undefined ? {} : { rg };
      for (const entry of [".git", "node_modules", "src"]) {
        mkdirSync(join(root, entry));
        file(
          entry + "/Test.ts",
          "hello --pre\nHELLO hello\n" + "x".repeat(500) + "hello",
        );
      }
      file("big", "hello" + "x".repeat(524288));
      file("binary", "hello\0");
      symlinkSync("src/Test.ts", join(root, "internal"));
      expect((await search(root, "outside-token", opts)).totalMatches).toBe(0);
      const results = await search(root, "hello", opts);
      expect(results.groups.map((g) => g.path)).toEqual(["src/Test.ts"]);
      expect(results.totalMatches).toBe(4);
      expect(results.groups[0]?.matches[0]).toMatchObject({
        line: 1,
        column: 1,
        endColumn: 6,
      });
      expect(
        results.groups[0]?.matches.at(-1)?.preview.length,
      ).toBeLessThanOrEqual(400);
      expect((await search(root, "--pre", opts)).totalMatches).toBe(1);
      expect(
        (
          await search(root, "^HEL+O", {
            ...opts,
            caseSensitive: true,
            regex: true,
          })
        ).totalMatches,
      ).toBe(1);
      expect(await search(root, "hello", { ...opts, limit: 2 })).toMatchObject({
        totalMatches: 2,
        truncated: true,
      });
      expect(
        (await search(root, "src/test", { ...opts, mode: "filename" }))
          .totalMatches,
      ).toBe(1);
      expect(
        (
          await search(root, "src/test", {
            ...opts,
            mode: "filename",
            caseSensitive: true,
          })
        ).totalMatches,
      ).toBe(0);
      await expect(search(root, "[", { ...opts, regex: true })).rejects.toThrow(
        "BAD_REQUEST",
      );
    },
  );
it("reports non-repository and handles staged, unstaged, rename, delete, binary and untracked diffs", async () => {
  expect((await gitStatus(root)).isRepo).toBe(false);
  git("init", "-b", "main");
  file("a b.ts", "first\n");
  file("binary", "\0A");
  file("old", "rename\n");
  file("delete", "gone\n");
  git("add", "--", "a b.ts", "binary", "old", "delete");
  git("commit", "-m", "base");
  git("branch", "upstream");
  git("switch", "upstream");
  git("commit", "--allow-empty", "-m", "behind");
  git("switch", "main");
  git("branch", "--set-upstream-to=upstream");
  git("commit", "--allow-empty", "-m", "ahead");
  git("mv", "old", "new");
  file("a b.ts", "second\n");
  git("add", "--", "a b.ts");
  file("a b.ts", "third\n");
  file("binary", "\0B");
  unlinkSync(join(root, "delete"));
  file("-extra", "value\n");
  const result = await gitStatus(root);
  expect(result).toMatchObject({
    isRepo: true,
    branch: "main",
    head: git("rev-parse", "HEAD").slice(0, 7),
    ahead: 1,
    behind: 1,
  });
  expect(result.staged).toContainEqual(
    expect.objectContaining({ path: "new", origPath: "old", status: "R" }),
  );
  expect(result.staged).toContainEqual(
    expect.objectContaining({ path: "a b.ts", additions: 1, deletions: 1 }),
  );
  expect(result.unstaged).toContainEqual(
    expect.objectContaining({ path: "delete", status: "D" }),
  );
  expect(result.untracked.map((c) => c.path)).toEqual(["-extra"]);
  expect((await gitDiff(root, "a b.ts", true)).diff).toContain("+second");
  expect((await gitDiff(root, "a b.ts")).diff).toContain("+third");
  expect((await gitDiff(root, "delete")).diff).toContain("-gone");
  expect((await gitDiff(root, "binary")).binary).toBe(true);
  expect((await gitDiff(root, "-extra")).diff).toContain("+value");
  expect((await gitDiff(root, "-extra", true)).diff).toBe("");
  await expect(gitDiff(root, "escape")).rejects.toThrow("FORBIDDEN");
  file("huge", "あ".repeat(100000));
  const diff = await gitDiff(root, "huge");
  expect(diff.truncated).toBe(true);
  expect(diff.diff).not.toContain("�");
  expect(Buffer.byteLength(diff.diff)).toBeLessThanOrEqual(262144);
});
it("limits status to the workspace subtree and treats Git pathspecs literally", async () => {
  git("init", "-b", "main");
  mkdirSync(join(root, "sub"));
  file("other", "outside");
  file("sub/other", "visible");
  file("sub/*", "literal");
  git("add", "other", "sub");
  const nested = join(root, "sub");
  const status = await gitStatus(nested);
  expect(status.staged.map((x) => x.path)).toEqual(["*", "other"]);
  const diff = await gitDiff(nested, "*", true);
  expect(diff.diff).toContain("literal");
  expect(diff.diff).not.toContain("visible");
  expect(diff.diff).not.toContain(root);
});
it("matches real snapshot directories and rejects remote, missing or unrelated roots", () => {
  const data = p.UpstreamSnapshotV1.parse(snapshot).result.snapshot;
  const w = data.navigation.workspaces[0]!;
  w.primaryDirectoryId = id(50);
  const primary = {
    directoryId: id(50),
    workerId: id(42),
    path: root,
    machine: "local",
  };
  data.navigation.directories.push(primary);
  expect(workspaceRoot(data, w.workspaceId)).toBe(root);
  primary.machine = "remote";
  expect(() => workspaceRoot(data, w.workspaceId)).toThrow("NOT_FOUND");
});
it("authenticates all five routes and exposes only relative paths in data and no payloads in audit", async () => {
  const logs: string[] = [];
  vi.spyOn(console, "log").mockImplementation((line) => logs.push(line));
  const raw = p.UpstreamSnapshotV1.parse(snapshot);
  raw.result.snapshot.navigation.workspaces[0]!.terminalDirectory = root;
  const { runner, children } = mock((c) => {
    if (c.args.includes("events")) return c.send(opened);
    c.send(raw);
    c.finish();
  });
  git("init", "-b", "main");
  file("private.ts", "SENSITIVE_BODY\n");
  const b = await serve(runner, {
    port: 0,
    dataDir: join(dir, "data"),
    maxScopes: ["read", "write"],
  });
  try {
    const base = "workspaces/" + place.workspaceId + "/";
    const { token } = await pair(b, ["read"]);
    const writeOnly = await pair(b, ["write"]);
    const get = (suffix: string) => http(b, base + suffix, undefined, token);
    const routes = {
      files: p.FileListResponseV1,
      "file?path=private.ts": p.FileContentResponseV1,
      "search?q=SENSITIVE_BODY": p.SearchResponseV1,
      "git/status": p.GitStatusResponseV1,
      "git/diff?path=private.ts&staged=false": p.GitDiffResponseV1,
    };
    for (const key of Object.keys(routes)) {
      expect((await http(b, base + key)).status).toBe(401);
      expect(
        (await http(b, base + key, undefined, writeOnly.token)).status,
      ).toBe(403);
    }
    expect(children).toHaveLength(1);
    for (const [suffix, schema] of Object.entries(routes)) {
      const res = await get(suffix);
      expect(res.status).toBe(200);
      schema.parse(res.json.data);
      expect(JSON.stringify(res.json)).not.toContain(root);
    }
    expect(
      (await http(b, "workspaces/" + id(100) + "/files", undefined, token))
        .status,
    ).toBe(404);
    for (const path of [
      "../secret",
      "/secret",
      "escape",
      "external/missing",
      "foo\\bad",
      "a\0b",
    ])
      expect((await get("file?path=" + encodeURIComponent(path))).status).toBe(
        403,
      );
    for (const path of [
      "file?path=a&path=b",
      "search?q=x&limit=201",
      "search?q=x&token=s",
      "git/status?x=2",
    ])
      expect((await get(path)).status).toBe(400);
    expect(
      JSON.stringify((await http(b, "snapshot", undefined, token)).json),
    ).not.toContain(root);
    for (const secret of [
      root,
      "private.ts",
      "SENSITIVE_BODY",
      token,
      "escape",
      "outside-token",
    ])
      expect(logs.join("")).not.toContain(secret);
  } finally {
    await b.stop();
  }
});
it("caps Git results and refuses repository configured filter commands", async () => {
  git("init", "-b", "main");
  for (let i = 0; i < 502; i++) file("change" + i, "data");
  const status = await gitStatus(root);
  expect(status.truncated).toBe(true);
  expect(status.untracked).toHaveLength(500);
  git("config", "filter.custom.clean", "false");
  await expect(gitStatus(root)).rejects.toThrow("FORBIDDEN");
  await expect(gitDiff(root, "change0")).rejects.toThrow("FORBIDDEN");
});
it("bounds pathological regex execution without ripgrep", async () => {
  file("test.txt", "x".repeat(20000) + "!");
  await expect(
    search(root, "^(x+)+$", { regex: true, rg: null }),
  ).rejects.toThrow("UPSTREAM_TIMEOUT");
});
