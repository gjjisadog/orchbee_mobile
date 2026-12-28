package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.ui.text.font.FontFamily
import com.orchbee.mobile.ui.theme.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.foldable.Layout
import com.orchbee.mobile.foldable.Posture
import com.orchbee.mobile.input.*
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import com.orchbee.mobile.terminal.*
import kotlinx.coroutines.delay
import kotlin.math.abs

@Composable
fun ColumnScope.SingleTerminalScreen(vm: WorkbenchViewModel) {
    TerminalPane(vm, vm.board.activePane, Modifier.weight(1f))
    Editor(vm)
}

@Composable
fun ExpandedWorkbenchScreen(vm: WorkbenchViewModel, dual: Boolean, left: Int?, gap: Int,
                            header: @Composable () -> Unit) {
    val b = vm.board
    if (!dual) Column { header(); SingleTerminalScreen(vm) }
    else if (left == null) Column {
        header()
        Row(Modifier.weight(1f)) {
            TerminalPane(vm, PaneSlot.LEFT, Modifier.weight(1f))
            Spacer(Modifier.width(gap.dp))
            TerminalPane(vm, PaneSlot.RIGHT, Modifier.weight(1f))
        }
        Editor(vm)
    } else Row {
        for (slot in PaneSlot.entries) {
            if (slot == PaneSlot.RIGHT) Spacer(Modifier.width(gap.dp))
            Column(if (slot == PaneSlot.LEFT) Modifier.width(left.dp) else Modifier.weight(1f)) {
                if (slot == b.activePane) header()
                TerminalPane(vm, slot, Modifier.weight(1f))
                if (slot == b.activePane) Editor(vm)
            }
        }
    }
}

@Composable
fun FlexModeScreen(vm: WorkbenchViewModel, layout: Layout) {
    val b = vm.board
    // Keep the editor mounted when IME insets force a one-region layout.
    val flex = layout.posture == Posture.FLEX_HORIZONTAL
    val offset = if (!flex && layout.after > layout.before) layout.before + layout.gap else 0
    val height = if (flex) layout.before + layout.gap + layout.after else maxOf(layout.before, layout.after)
    Column(Modifier.offset(y = offset.dp).height(height.dp)) {
        TerminalPane(vm, b.activePane, if (flex) Modifier.height(layout.before.dp) else Modifier.weight(1f))
        Spacer(Modifier.height(if (flex) layout.gap.dp else 0.dp))
        Column((if (flex) Modifier.height(layout.after.dp) else Modifier).verticalScroll(rememberScrollState())) {
            if (flex && layout.after >= 160) Text("活动目标 · ${b.active.terminalId?.takeLast(8)} · ${b.connectionState}")
            Editor(vm, layout.compact || layout.after < 220, layout.after < 192)
            b.notice?.let { Notice(it) { b.notice = null } }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun TerminalPane(vm: WorkbenchViewModel, slot: PaneSlot, modifier: Modifier) {
    val b = vm.board
    val active = slot == b.activePane
    val p = b.pane(slot)
    val target = p.terminalId ?: return
    val supported = remember { secureTerminalAvailable() }
    val clipboard = LocalClipboardManager.current
    val focus = remember { FocusRequester() }
    var selection by remember(p.sid) { mutableStateOf("") }
    var grid by remember(p.sid) { mutableStateOf<Grid?>(null) }
    var warning by remember(p.leaseId) { mutableStateOf<ViewScroll?>(null) }
    var warned by remember(p.leaseId) { mutableStateOf(false) }
    fun scroll(event: ViewScroll) {
        if (b.activePane != slot || b.active.sid != p.sid) return
        if (b.writable) {
            if (!warned) warning = event else b.scroll(event.direction, event.lines)
        } else if (b.online && b.snapshot?.agents?.any { it.terminalId == target } == true) vm.history(slot)
    }
    val scrolling by rememberUpdatedState(::scroll)
    LaunchedEffect(grid, p.syncRemoteSize, p.leaseId, active) {
        if (active && p.syncRemoteSize) {
            delay(150)
            if (b.activePane == slot && b.active.leaseId == p.leaseId) grid?.let(b::resize)
        }
    }
    val border = if (active) colors.brandAccent else colors.borderSubtle
    var menu by remember(p.sid) { mutableStateOf(false) }
    val controlling = p.controlState == ControlState.CONTROLLING
    val name = b.snapshot?.agents?.find { it.terminalId == target }?.name ?: target.takeLast(8)
    val size = "${p.sourceWidth}×${p.sourceHeight}"
    Column(modifier.fillMaxWidth().clip(inset).border(if (active) 1.5.dp else 1.dp, border, inset).padding(2.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surfaceSubtle)) {
            val showSize = maxWidth >= 340.dp && selection.isEmpty() && !p.viewingHistory || maxWidth >= 460.dp
            Row(Modifier.height(39.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.weight(1f).fillMaxHeight().clickable { b.select(slot) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Dot(if (active) colors.brandAccent else colors.idle, if (active) "活动栏" else "激活此栏")
                    Line(name, Modifier.weight(1f), active)
                    if (showSize) Badge(size)
                    Badge(if (p.stale) "已失联" else p.controlState.label, when {
                        p.stale -> colors.error
                        controlling -> colors.brandAccent
                        else -> colors.textSecondary
                    }, controlling && !p.stale)
                }
                if (active && (controlling || p.controlState == ControlState.REQUESTING))
                    PanelButton("释放", highlighted = true) { b.release() }
                else if (active) PanelButton("控制", enabled = supported && b.canWrite && !p.stale &&
                    !p.viewingHistory && p.controlState == ControlState.READ_ONLY && !vm.working) {
                    focus.requestFocus()
                    b.acquire()
                }
                if (selection.isNotEmpty()) PanelButton("复制", highlighted = true) {
                    clipboard.setText(AnnotatedString(selection))
                    selection = ""
                }
                if (p.viewingHistory && supported) PanelButton("实时") { b.history(slot, null) }
                Box {
                    Tool(Icons.Outlined.MoreHoriz, "终端菜单") { menu = true }
                    DropdownMenu(menu, { menu = false }, containerColor = colors.surfaceOverlay) {
                        if (!showSize) DropdownMenuItem({ Text("$name · $size") }, { menu = false; b.select(slot) })
                        if (!p.viewingHistory) DropdownMenuItem({ Text("查看历史") }, {
                            menu = false
                            if (p.writable) scroll(ViewScroll(ScrollDirection.up, 12)) else vm.history(slot)
                        }, enabled = b.online && !p.stale)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ b.zoom(-1) }) { Text("−") }
                            Badge("${b.fontSp}sp")
                            TextButton({ b.zoom(1) }) { Text("+") }
                        }
                        DropdownMenuItem({ Text("同步远端尺寸") }, { b.sync(!p.syncRemoteSize) },
                            trailingIcon = { Switch(p.syncRemoteSize, null, enabled = active && b.writable) },
                            enabled = active && b.writable)
                        DropdownMenuItem({ Text("返回看板") }, { menu = false; b.back() })
                    }
                }
            }
        }
        HorizontalDivider()
        if (p.pendingWriteUnknown) Text("上次输入结果未知，请核实", color = MaterialTheme.colorScheme.error)
        if (p.viewingHistory) {
            if (!supported) Text("安全通道不可用，仅可读取文本")
            SelectionContainer { Text(p.historyText.orEmpty(), Modifier.verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace) }
        } else key(slot, p.sid) {
            val surface = Modifier.fillMaxSize().focusRequester(focus)
                .onFocusChanged { if (active && !it.isFocused) b.modifiers() }
                .onPreviewKeyEvent { active && b.activePane == slot && b.active.sid == p.sid && b.hardware(it.nativeKeyEvent) }
                .focusable()
                .pointerInput(slot, p.sid) {
                    awaitEachGesture {
                        val down = awaitFirstDown(false, PointerEventPass.Initial)
                        b.select(slot)
                        focus.requestFocus()
                        var scale = 1f
                        var pinch = false
                        var delta = 0f
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.size > 1) {
                                pinch = true
                                scale *= event.calculateZoom()
                                if (scale > 1.09f || scale < 0.91f) {
                                    b.zoom(if (scale > 1) 1 else -1)
                                    scale = 1f
                                }
                                event.changes.forEach { it.consume() }
                            }
                            delta = event.changes.first().position.y - down.position.y
                        } while (event.changes.any { it.pressed })
                        if (!pinch && abs(delta) > 56.dp.toPx()) scrolling(ViewScroll(
                            if (delta < 0) ScrollDirection.up else ScrollDirection.down,
                            (abs(delta) / 20.dp.toPx()).toInt().coerceIn(1, 100)))
                    }
                }
            Box(surface) {
                TerminalWebView(p.latestFrame, Modifier.fillMaxSize(), slot.name.lowercase(),
                    readOnly = !active || !b.writable, fontSp = b.fontSp,
                    onRendererGone = { if (b.pane(slot).sid == p.sid) b.release(slot) },
                    onMessage = { msg ->
                        if (b.pane(slot).sid == p.sid) when (msg) {
                            is Grid -> grid = msg
                            is Selection -> selection = msg.text
                            is ViewScroll -> scroll(msg)
                            else -> Unit
                        }
                    }, fallback = {
                        LaunchedEffect(p.sid) {
                            b.release(slot)
                            if (b.online && p.sid != null) vm.history(slot)
                        }
                        Text("安全通道不可用，仅可读取文本")
                    })
            }
        }
    }
    warning?.let { event ->
        Confirm("继续滚动", "备用屏或鼠标模式可能将滚动传给应用", { warning = null }) {
            warning = null
            warned = true
            if (b.activePane == slot && b.active.leaseId == p.leaseId) b.scroll(event.direction, event.lines)
        }
    }
}

@Composable
private fun PanelButton(label: String, enabled: Boolean = true, highlighted: Boolean = false, click: () -> Unit) {
    OutlinedButton(click, Modifier.widthIn(min = 44.dp).height(32.dp), enabled = enabled, shape = cap,
        border = BorderStroke(1.dp, if (highlighted) colors.brandAccent else colors.borderStrong),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (highlighted) colors.brandAccent else colors.surfaceRaised,
            contentColor = if (highlighted) colors.brandOnAccent else colors.textPrimary),
        contentPadding = PaddingValues(horizontal = 6.dp)) {
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}
