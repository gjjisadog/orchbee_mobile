import { z } from "zod";
import { Id } from "./decimal.js";

export const RelPathSchema = z
  .string()
  .max(1024)
  .regex(/^[^\\\p{Cc}]*$/u)
  .refine(
    (path) =>
      path === "" ||
      path
        .split("/")
        .every((part) => part !== "" && part !== "." && part !== ".."),
  );
export type RelPath = z.infer<typeof RelPathSchema>;
export const GitCodeSchema = z.enum(["M", "A", "D", "R", "U", "?"]);
export type GitCode = z.infer<typeof GitCodeSchema>;
const filePath = RelPathSchema.min(1);
const count = z.int().nonnegative(),
  pos = z.int().positive();
const workspaceId = Id;
export const FileEntryV1 = z.strictObject({
  name: filePath.refine((s) => !s.includes("/")),
  path: filePath,
  kind: z.enum(["file", "dir"]),
  size: count.nullable(),
  gitStatus: GitCodeSchema.nullish(),
});
export const FileListResponseV1 = z.strictObject({
  workspaceId,
  path: RelPathSchema,
  entries: FileEntryV1.array().max(500),
  truncated: z.boolean(),
});
export const FileContentResponseV1 = z.strictObject({
  workspaceId,
  path: filePath,
  binary: z.boolean(),
  size: count,
  text: z.string().nullable(),
  lineCount: count,
  truncated: z.boolean(),
  language: z.string().nullable(),
});
export const SearchMatchV1 = z
  .strictObject({
    line: pos,
    column: pos,
    endColumn: pos,
    preview: z
      .string()
      .max(400)
      .regex(/^[^\r\n]*$/),
  })
  .refine((m) => m.endColumn >= m.column);
export const SearchFileGroupV1 = z.strictObject({
  path: filePath,
  matches: SearchMatchV1.array().max(200),
});
export const SearchResponseV1 = z.strictObject({
  workspaceId,
  query: z.string().min(1),
  mode: z.enum(["content", "filename"]),
  groups: SearchFileGroupV1.array().max(200),
  totalMatches: count.max(200),
  truncated: z.boolean(),
});
export const GitFileChangeV1 = z.strictObject({
  path: filePath,
  status: GitCodeSchema,
  origPath: filePath.nullish(),
  staged: z.boolean(),
  additions: count.nullish(),
  deletions: count.nullish(),
});
const changes = GitFileChangeV1.array().max(500);
export const GitStatusResponseV1 = z.strictObject({
  workspaceId,
  isRepo: z.boolean(),
  branch: z.string().nullable(),
  head: z.string().nullable(),
  ahead: count,
  behind: count,
  staged: changes,
  unstaged: changes,
  untracked: changes,
  truncated: z.boolean(),
});
export const GitDiffResponseV1 = z.strictObject({
  workspaceId,
  path: filePath,
  staged: z.boolean(),
  binary: z.boolean(),
  diff: z.string(),
  truncated: z.boolean(),
});
export type FileEntryV1 = z.infer<typeof FileEntryV1>;
export type FileListResponseV1 = z.infer<typeof FileListResponseV1>;
export type FileContentResponseV1 = z.infer<typeof FileContentResponseV1>;
export type SearchMatchV1 = z.infer<typeof SearchMatchV1>;
export type SearchFileGroupV1 = z.infer<typeof SearchFileGroupV1>;
export type SearchResponseV1 = z.infer<typeof SearchResponseV1>;
export type GitFileChangeV1 = z.infer<typeof GitFileChangeV1>;
export type GitStatusResponseV1 = z.infer<typeof GitStatusResponseV1>;
export type GitDiffResponseV1 = z.infer<typeof GitDiffResponseV1>;
