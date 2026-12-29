package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import com.orchbee.mobile.ui.theme.*

@Composable
internal fun InspectorTools(selected: InspectorTab?, choose: (InspectorTab) -> Unit) {
    for (tab in InspectorTab.entries) {
        val (icon, title) = when (tab) {
            InspectorTab.FILES -> Icons.Outlined.Folder to "文件"
            InspectorTab.SEARCH -> Icons.Outlined.Search to "搜索"
            InspectorTab.GIT -> Icons.Outlined.AccountTree to "Git"
        }
        val active = selected == tab
        IconToggleButton(active, { choose(tab) }, Modifier.size(36.dp)
            .background(if (active) colors.surfaceSelected else colors.surfaceSubtle, inset)) {
            Icon(icon, title, Modifier.size(19.dp), if (active) colors.blocked else colors.textSecondary)
        }
    }
}

@Composable
internal fun RightInspectorPane(vm: WorkbenchViewModel, exclusive: Boolean, close: () -> Unit, opened: () -> Unit) {
    val b = vm.board
    val e = vm.explorer
    val tab = b.rightInspectorTab
    val workspace = e.activeWorkspaceId
    val workspaces = b.snapshot?.workspaces.orEmpty()
    Column(Modifier.fillMaxSize().background(colors.surfaceSubtle)) {
        Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            InspectorTools(tab) { b.openRightSidebar(it, exclusive) }
            Spacer(Modifier.weight(1f))
            Tool(Icons.Outlined.ChevronRight, "收起工作区面板", click = close)
        }
        HorizontalDivider()
        if (!b.online || workspace == null) {
            Hint(if (b.online) "暂无工作区" else "等待连接…")
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            var menu by remember { mutableStateOf(false) }
            Box(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().clickable(workspaces.size > 1) { menu = true }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Line(workspaces.find { it.workspaceId == workspace }?.label ?: workspace, Modifier.weight(1f), true)
                    if (workspaces.size > 1) Icon(Icons.Outlined.ExpandMore, "切换工作区", Modifier.size(16.dp))
                }
                DropdownMenu(menu, { menu = false }) {
                    for (w in workspaces) DropdownMenuItem({ Line(w.label) }, {
                        menu = false
                        e.selectWorkspace(w.workspaceId)
                    })
                }
            }
            Tool(Icons.Outlined.Refresh, "刷新当前页签") {
                when (tab) {
                    InspectorTab.FILES -> e.refreshDirectory()
                    InspectorTab.SEARCH -> e.search()
                    InspectorTab.GIT -> e.refreshGit()
                }
            }
        }
        key(workspace, tab) {
            when (tab) {
                InspectorTab.FILES -> LazyColumn { directory(e, DirectoryKey(workspace, ""), 0, opened) }
                InspectorTab.SEARCH -> SearchPane(e, opened)
                InspectorTab.GIT -> GitPane(e, opened)
            }
        }
    }
}

@Composable
internal fun Hint(text: String, retry: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        if (retry != null) TextButton(retry) { Text("重试") }
    }
}

@Composable
private fun GitCode(code: String) {
    Badge(code, when (code) {
        "A", "?" -> colors.done
        "D", "U" -> colors.error
        "R" -> colors.ca
        else -> colors.blocked
    })
}

private fun LazyListScope.directory(e: ExplorerController, key: DirectoryKey, depth: Int, opened: () -> Unit) {
    if (e.directoryLoading(key)) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    e.directoryErrors[key]?.let { item { Hint(it) { e.refreshDirectory(key.path) } } }
    val listing = e.directories[key] ?: return
    if (listing.entries.isEmpty()) item { Hint("空目录") }
    for (entry in listing.entries) {
        // Only descend into immediate children, even on malformed or cyclic responses.
        if (entry.path.substringBeforeLast('/', "") != key.path) continue
        val child = DirectoryKey(key.workspaceId, entry.path)
        val folder = entry.kind == "dir"
        val expanded = folder && e.expandedDirs[child] == true
        item {
            val guide = colors.borderDefault
            val indent = depth.coerceAtMost(8)
            Row(Modifier.fillMaxWidth().height(36.dp).clickable {
                if (folder) e.toggleDirectory(entry.path) else { e.openFile(entry.path); opened() }
            }.drawBehind {
                repeat(indent) {
                    val x = (14 + it * 12).dp.toPx()
                    drawLine(guide, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
            }.padding(start = (6 + indent * 12).dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (folder) Icon(if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
                    if (expanded) "折叠" else "展开", Modifier.size(14.dp))
                else Spacer(Modifier.width(14.dp))
                Icon(if (folder) Icons.Outlined.Folder else Icons.Outlined.Description, null, Modifier.size(16.dp),
                    if (folder) colors.blocked else colors.textMuted)
                Line(entry.name, Modifier.weight(1f))
                entry.gitStatus?.let { GitCode(it) }
                if (expanded) Tool(Icons.Outlined.Refresh, "刷新目录") { e.refreshDirectory(entry.path) }
            }
        }
        if (expanded) directory(e, child, depth + 1, opened)
    }
    if (listing.truncated) item { Hint("目录过大，仅显示部分条目") }
}

internal fun matchPreview(match: SearchMatchV1, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    // Bridge keeps at most 120 UTF-16 units before the match.
    val start = minOf(match.column - 1, 120, match.preview.length)
    val end = start + minOf(match.endColumn - match.column, match.preview.length - start)
    val from = (start - 8).coerceAtLeast(0)
    if (from > 0) append("…")
    append(match.preview.substring(from, start))
    withStyle(style) { append(match.preview.substring(start, end)) }
    append(match.preview.substring(end))
}

@Composable
private fun ColumnScope.SearchPane(e: ExplorerController, opened: () -> Unit) {
    val focus = LocalFocusManager.current
    fun search() { focus.clearFocus(); e.search() }
    OutlinedTextField(e.searchQuery, { e.searchQuery = it }, Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        placeholder = { Text("搜索工作区") }, singleLine = true, trailingIcon = {
            Tool(Icons.Outlined.Search, "执行搜索", click = ::search)
        }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }))
    Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Segments(listOf("内容", "文件名"), if (e.searchMode == "content") 0 else 1) {
                e.searchMode = if (it == 0) "content" else "filename"
            }
        }
        @Composable fun option(label: String, active: Boolean, change: (Boolean) -> Unit) {
            Box(Modifier.size(36.dp).background(if (active) colors.surfaceSelected else colors.surfaceSubtle, cap)
                .toggleable(active, onValueChange = change), contentAlignment = Alignment.Center) {
                Text(label, color = if (active) colors.blocked else colors.textSecondary, fontFamily = FontFamily.Monospace)
            }
        }
        option("Aa", e.caseSensitive) { e.caseSensitive = it }
        option(".*", e.regex) { e.regex = it }
    }
    if (e.searchLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    e.searchError?.let { Hint(it, ::search) }
    val result = e.searchResult ?: return
    key(result) {
        LazyColumn {
            if (result.groups.isEmpty()) item { Hint("没有匹配结果") }
            for (group in result.groups) {
                item {
                    Row(Modifier.background(colors.surfaceRaised).clickable { e.openFile(group.path); opened() }
                        .padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Line(group.path, Modifier.weight(1f), true)
                        Badge(group.matches.size.toString())
                    }
                }
                items(group.matches) { match ->
                    Row(Modifier.fillMaxWidth().clickable { e.openFile(group.path, match.line); opened() }
                        .padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Badge(match.line.toString())
                        Text(matchPreview(match, SpanStyle(colors.brandOnAccent, background = colors.brandAccent)),
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (result.truncated) item { Hint("仅显示部分结果，请缩小搜索范围") }
        }
    }
}

@Composable
private fun GitPane(e: ExplorerController, opened: () -> Unit) {
    if (e.gitLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    e.gitError?.let { Hint(it, e::refreshGit); return }
    val git = e.gitStatus ?: return
    if (!git.isRepo) { Hint("当前工作区不是 Git 仓库"); return }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Badge(git.branch ?: "HEAD", colors.ca)
        git.head?.let { Badge(it.take(8)) }
        Badge("↑${git.ahead} ↓${git.behind}")
    }
    LazyColumn {
        if (!git.truncated && git.staged.isEmpty() && git.unstaged.isEmpty() && git.untracked.isEmpty())
            item { Hint("✓ 工作区干净") }
        for ((label, changes) in listOf("已暂存" to git.staged, "变更" to git.unstaged, "未跟踪" to git.untracked)) {
            if (changes.isEmpty()) continue
            item { Hint("$label · ${changes.size}") }
            items(changes) { change ->
                Row(Modifier.fillMaxWidth().clickable { e.openDiff(change.path, change.staged); opened() }
                    .padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GitCode(change.status)
                    Column(Modifier.weight(1f)) {
                        Line(change.path.substringAfterLast('/'))
                        Text(change.path.substringBeforeLast('/', "."), style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    change.additions?.let { Text("+$it", color = colors.done, style = MaterialTheme.typography.labelSmall) }
                    change.deletions?.let { Text("−$it", color = colors.error, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
        if (git.truncated) item { Hint("变更过多，仅显示部分文件") }
    }
}
