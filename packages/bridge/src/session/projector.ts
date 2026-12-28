import {
  SnapshotV1,
  type NodeV1,
  type Cursor,
  type AgentV1,
  type UpstreamAgentGetV1,
  type UpstreamAgentListV1,
  type UpstreamSnapshotV1,
} from "@orchbee-mobile/protocol";
import { BridgeError } from "../error.js";
export type Workbench = UpstreamSnapshotV1["result"]["snapshot"];
export type Row = UpstreamAgentListV1["result"]["items"][number];
type Tree = Workbench["terminalContexts"][number]["tabs"][number]["root"];
export function safeLabel(value: unknown) {
  if (typeof value !== "string") return null;
  const s = value.trim();
  return /^[\p{L}\p{N} _().-]{1,80}$/u.test(s) ? s : null;
}
export function projectAgent(
  row: Row | UpstreamAgentGetV1["result"]["agent"],
): AgentV1 | null {
  if (
    !("placement" in row) ||
    !row.placement ||
    !("terminalId" in row.placement)
  )
    return null;
  const { terminalId, panelId, presentationId } = row.placement;
  return {
    terminalId,
    panelId,
    presentationId,
    name: "name" in row ? safeLabel(row.name) : null,
    provider: safeLabel(row.provider) ?? "unknown",
    status: row.status === "ended" ? "unknown" : row.status,
    sequence:
      row.terminal && "sequence" in row.terminal ? row.terminal.sequence : null,
  };
}
export function panelTerminals(node: Extract<Tree, { kind: "panel" }>) {
  return "content" in node
    ? []
    : [node.primaryPresentation, ...node.childPresentations].flatMap((p) =>
        p.binding
          ? [
              {
                presentationId: p.presentationId,
                terminalId: p.binding.terminalId,
              },
            ]
          : [],
      );
}
export function findPanel(s: Workbench, id: string) {
  function visit(t: Tree): Extract<Tree, { kind: "panel" }> | undefined {
    if (t.kind === "panel") return t.panelId === id ? t : undefined;
    return visit(t.children[0]!.node) ?? visit(t.children[1]!.node);
  }
  for (const ctx of s.terminalContexts)
    for (const tab of ctx.tabs) {
      const found = visit(tab.root);
      if (found) return found;
    }
  throw new BridgeError("NOT_FOUND");
}
export function projectSnapshot(
  s: Workbench,
  rows: Row[],
  cursor: Cursor,
): SnapshotV1 {
  const { navigation, sessionId, revision } = s;
  const contexts = new Map(
    s.terminalContexts.map((c) => [c.terminalContextId, c]),
  );
  const byId = new Map(navigation.workspaces.map((w) => [w.workspaceId, w]));
  const placements = new Set<string>();
  const workspaces = (navigation.workspaceOrder ?? [...byId.keys()]).map(
    (workspaceId, i) => {
      const w = byId.get(workspaceId);
      if (!w) throw new BridgeError("PROTOCOL_ERROR");
      const tabs = (contexts.get(w.terminalContextId)?.tabs ?? []).map(
        (tab, j) => {
          function visit(n: Tree): NodeV1 {
            if (n.kind === "split")
              return {
                kind: n.kind,
                orientation: n.orientation,
                children: [
                  visit(n.children[0]!.node),
                  visit(n.children[1]!.node),
                ],
              };
            const terminals = panelTerminals(n);
            for (const t of terminals)
              placements.add(
                workspaceId +
                  w!.terminalContextId +
                  tab.tabId +
                  n.panelId +
                  t.presentationId +
                  t.terminalId,
              );
            return { kind: n.kind, panelId: n.panelId, terminals };
          }
          return {
            tabId: tab.tabId,
            label: safeLabel(tab.label) ?? "Tab " + (j + 1),
            root: visit(tab.root),
          };
        },
      );
      return {
        workspaceId,
        label: safeLabel(w.label) ?? "Workspace " + (i + 1),
        tabs,
      };
    },
  );
  const agents = rows.flatMap((row) => {
    const p = row.placement,
      a = projectAgent(row);
    return a &&
      p &&
      "workspaceId" in p &&
      p.workspaceId &&
      placements.has(
        p.workspaceId +
          p.terminalContextId +
          p.tabId +
          p.panelId +
          p.presentationId +
          p.terminalId,
      )
      ? [a]
      : [];
  });
  return SnapshotV1.parse({ sessionId, revision, cursor, workspaces, agents });
}
