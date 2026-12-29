import { readFileSync } from "node:fs";
import { it, expect } from "vitest";
import * as p from "../src/index.js";
const sample = JSON.parse(
  readFileSync(
    new URL("../fixtures/workspace-explorer.v1.json", import.meta.url),
    "utf8",
  ),
);
it("validates all five strict explorer payloads", () => {
  for (const [name, schema] of Object.entries({
    files: p.FileListResponseV1,
    file: p.FileContentResponseV1,
    search: p.SearchResponseV1,
    gitStatus: p.GitStatusResponseV1,
    gitDiff: p.GitDiffResponseV1,
  })) {
    expect(schema.parse(sample[name])).toEqual(sample[name]);
    expect(schema.safeParse({ ...sample[name], root: "/tmp" }).success).toBe(
      false,
    );
  }
});
it.each([
  "/",
  "/secret",
  "..",
  ".",
  "a/../b",
  "a/.",
  "a//b",
  "a/",
  "a\\b",
  "a\0b",
  "a\nb",
  "a\x7f",
  "x".repeat(1025),
])("blocks unsafe path %j", (path) =>
  expect(p.RelPathSchema.safeParse(path).success).toBe(false),
);
it("accepts root and unicode and limits search previews", () => {
  for (const path of ["", "源码/文件 1.ts", ".hidden", "x".repeat(1024)])
    expect(p.RelPathSchema.parse(path)).toBe(path);
  for (const preview of ["line\nbreak", "x".repeat(401)])
    expect(
      p.SearchMatchV1.safeParse({ line: 1, column: 1, endColumn: 2, preview })
        .success,
    ).toBe(false);
});
