package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
            b.notice?.let { Text(it) }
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
    val border = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(modifier.fillMaxWidth().border(if (active) 2.dp else 1.dp, border).padding(2.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton({ b.select(slot) }) { Text(if (active) "活动栏" else "激活") }
            Text(if (p.stale) "已过期 · ${p.controlState.label}" else p.controlState.label,
                style = MaterialTheme.typography.labelMedium)
            if (active && p.controlState in listOf(ControlState.REQUESTING, ControlState.CONTROLLING))
                TextButton({ b.release() }) { Text("释放") }
            else if (active) TextButton({ focus.requestFocus(); b.acquire() }, enabled = supported && b.canWrite && !p.stale && !p.viewingHistory &&
                p.controlState == ControlState.READ_ONLY && !vm.working) { Text("申请控制") }
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("${target.takeLast(8)} · ${p.sourceWidth}×${p.sourceHeight} · ${b.connectionState}")
                if (p.viewingHistory && supported) TextButton({ b.history(slot, null) }) { Text("回到实时") }
                else TextButton({
                    if (p.writable) scroll(ViewScroll(ScrollDirection.up, 12)) else vm.history(slot)
                }, enabled = b.online && !p.stale) { Text("历史") }
                TextButton({ b.zoom(-1) }) { Text("−") }
                Text("${b.fontSp} sp")
                TextButton({ b.zoom(1) }) { Text("+") }
                TextButton({ b.sync(!p.syncRemoteSize) }, enabled = active && b.writable) {
                    Text("同步远端尺寸 · " + if (p.syncRemoteSize) "开" else "关")
                }
                if (selection.isNotEmpty()) TextButton({
                    clipboard.setText(AnnotatedString(selection)); selection = ""
                }) { Text("复制选区") }
                TextButton(b::back) { Text("看板") }
            }
        }
        if (p.pendingWriteUnknown) Text("上次输入结果未知，请核实", color = MaterialTheme.colorScheme.error)
        if (p.viewingHistory) {
            if (supported) TextButton({ b.history(slot, null) }) { Text("回到实时") }
            else Text("安全通道不可用，仅可读取文本")
            SelectionContainer { Text(p.historyText.orEmpty(), Modifier.verticalScroll(rememberScrollState())) }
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
