package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.state.*
import com.orchbee.mobile.ui.theme.*

internal enum class DiffLine { ADD, DELETE, HUNK, PLAIN }

internal fun diffLines(lines: List<String>): List<DiffLine> {
    var hunk = false
    return lines.map { line ->
        when {
            line.startsWith("@@ ") -> { hunk = true; DiffLine.HUNK }
            line.startsWith("diff --git ") -> { hunk = false; DiffLine.PLAIN }
            hunk && line.startsWith('+') -> DiffLine.ADD
            hunk && line.startsWith('-') -> DiffLine.DELETE
            else -> DiffLine.PLAIN
        }
    }
}

@Composable
internal fun CodePreviewPane(vm: WorkbenchViewModel, tab: StageTab) {
    val e = vm.explorer
    val file = e.fileContent
    val diff = e.gitDiff
    val path = when (tab) {
        is FilePreviewTab -> tab.path
        is DiffPreviewTab -> tab.path
        else -> return
    }
    Column(Modifier.fillMaxSize().background(colors.surfaceCanvas)) {
        Row(Modifier.height(40.dp).background(colors.surfaceSubtle).padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Line(path.replace("/", " › "), bold = true)
                if (tab is DiffPreviewTab) Badge(if (tab.staged) "Staged" else "Working Tree", colors.ca)
                if (file != null) {
                    file.language?.let { Badge(it, colors.ca) }
                    Text("${file.size} B · ${file.lineCount} 行", color = colors.textMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
            Tool(Icons.Outlined.Refresh, "刷新预览", vm.board.online, e::refreshPreview)
            Tool(Icons.Outlined.Close, "关闭预览") { vm.board.closeTab(tab.key) }
        }
        HorizontalDivider()
        val text = file?.text ?: diff?.diff
        when {
            !vm.board.online -> Hint("已离线，等待重新连接")
            e.previewLoading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            e.previewError != null -> Hint(e.previewError.orEmpty(), e::refreshPreview)
            file?.binary == true || diff?.binary == true -> Hint("二进制文件，无法显示文本预览")
            text == null -> Hint("暂无预览", e::refreshPreview)
            text.isEmpty() -> Hint(if (diff == null) "空文件" else "没有可显示的变更")
            else -> {
                val lines = remember(text) { text.removeSuffix("\n").split('\n') }
                val highlight = (tab as? FilePreviewTab)?.highlightLine
                val kinds = remember(lines, tab.key) { if (tab is DiffPreviewTab) diffLines(lines) else null }
                if (file?.truncated == true || diff?.truncated == true) Hint("内容已截断，仅显示前半部分")
                if (highlight != null && highlight > lines.size) Hint("第 $highlight 行超出当前预览范围")
                val state = rememberLazyListState()
                LaunchedEffect(highlight, lines) {
                    if (highlight != null && highlight <= lines.size) state.scrollToItem(highlight - 1)
                }
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val width = maxWidth
                    SelectionContainer {
                        LazyColumn(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()), state = state) {
                            itemsIndexed(lines) { index, line ->
                                val selected = index + 1 == highlight
                                val tint = when (kinds?.get(index)) {
                                    DiffLine.ADD -> colors.done
                                    DiffLine.DELETE -> colors.error
                                    DiffLine.HUNK -> colors.ca
                                    else -> if (selected) colors.brandAccent else Color.Transparent
                                }
                                Row(Modifier.widthIn(min = width).background(tint.copy(alpha = tint.alpha * .14f))
                                    .then(if (selected) Modifier.stripe(colors.brandAccent, 2) else Modifier)) {
                                    if (kinds == null) androidx.compose.foundation.text.selection.DisableSelection {
                                        Text((index + 1).toString(), Modifier.width(64.dp).padding(end = 10.dp),
                                            color = colors.textMuted, textAlign = TextAlign.End,
                                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                    }
                                    Text(line.removeSuffix("\r"), Modifier.padding(horizontal = 6.dp), softWrap = false,
                                        color = if (selected || tint == Color.Transparent) colors.textPrimary else tint,
                                        style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
