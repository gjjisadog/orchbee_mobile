package com.orchbee.mobile.input

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import com.orchbee.mobile.protocol.Status
import com.orchbee.mobile.terminal.secureTerminalAvailable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.*
import com.orchbee.mobile.ui.theme.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.protocol.Key
import com.orchbee.mobile.state.*

fun WorkbenchController.hardware(event: KeyEvent): Boolean {
    if (!writable || event.action != KeyEvent.ACTION_DOWN || event.isMetaPressed ||
        event.isAltPressed && event.keyCode == KeyEvent.KEYCODE_TAB) return false
    val stroke = when (event.keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> Fixed(Key.esc)
        KeyEvent.KEYCODE_TAB -> Fixed(Key.tab)
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Fixed(Key.enter)
        KeyEvent.KEYCODE_DPAD_UP -> Fixed(Key.up)
        KeyEvent.KEYCODE_DPAD_DOWN -> Fixed(Key.down)
        KeyEvent.KEYCODE_DPAD_LEFT -> Fixed(Key.left)
        KeyEvent.KEYCODE_DPAD_RIGHT -> Fixed(Key.right)
        KeyEvent.KEYCODE_DEL -> Characters("\u007f")
        else -> {
            val code = event.getUnicodeChar(event.metaState and
                (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
            if (code <= 0) return false
            Characters(String(Character.toChars(code)))
        }
    }
    key(stroke, event.isCtrlPressed, event.isAltPressed)
    return true
}

@Suppress("DEPRECATION")
@Composable
private fun ProgrammingKeyBar(vm: WorkbenchViewModel) {
    val b = vm.board
    val p = b.active
    val clipboard = LocalClipboardManager.current
    var macros by remember(p.leaseId) { mutableStateOf(false) }
    @Composable fun button(label: String, active: Boolean = false, action: () -> Unit) {
        val lit = active && b.writable
        Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
            contentDescription = label
            selected = active
        }.clickable(enabled = b.writable, role = Role.Button) {
            if (b.active.leaseId == p.leaseId && b.writable) action()
        }.padding(2.dp, 5.dp).background(if (lit) colors.blocked else colors.borderStrong, cap)
            .padding(bottom = if (lit) 1.dp else 2.dp).background(if (lit) colors.brandAccent else colors.surfaceRaised, cap)
            .border(1.dp, if (lit) colors.brandAccent else colors.borderDefault, cap).padding(horizontal = 7.dp),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(when (label) {
                "Ctrl+C" -> "^C"
                "回车" -> "↵"
                else -> label
            }, fontFamily = FontFamily.Monospace, fontWeight = if (lit) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    lit -> colors.brandOnAccent
                    b.writable -> colors.textPrimary
                    else -> colors.textMuted.copy(alpha = .65f)
                }, style = MaterialTheme.typography.labelLarge)
        }
    }
    val edge = with(androidx.compose.ui.platform.LocalDensity.current) { 24.dp.toPx() }
    Row(Modifier.fillMaxWidth()
        .systemGestureExclusion { androidx.compose.ui.geometry.Rect(0f, 0f, edge, it.size.height.toFloat()) }
        .systemGestureExclusion {
            val right = it.size.width.toFloat()
            androidx.compose.ui.geometry.Rect(right - edge, 0f, right, it.size.height.toFloat())
        }.padding(horizontal = 10.dp).horizontalScroll(rememberScrollState())) {
        button("Esc") { b.key(Fixed(Key.esc)) }
        button("Tab") { b.key(Fixed(Key.tab)) }
        Spacer(Modifier.width(4.dp))
        button("Ctrl", b.ctrl) { b.modifiers(true) }
        button("Alt", b.alt) { b.modifiers(false) }
        Spacer(Modifier.width(4.dp))
        button("←") { b.key(Fixed(Key.left)) }
        button("↑") { b.key(Fixed(Key.up)) }
        button("↓") { b.key(Fixed(Key.down)) }
        button("→") { b.key(Fixed(Key.right)) }
        Spacer(Modifier.width(4.dp))
        button("Ctrl+C") { b.key(Fixed(Key.ctrlC)) }
        button("粘贴") {
            val text = clipboard.getText()?.text.orEmpty()
            if (text.toByteArray().size !in 1..16384) b.notice = "剪贴板为空或超过 16 KiB，未发送"
            else b.dialog = PasteConfirm(p.terminalId!!, p.leaseId!!, text)
        }
        button("宏") { macros = true }
        Spacer(Modifier.width(4.dp))
        button("回车") { b.key(Fixed(Key.enter)) }
        button(if (b.direct) "改用草稿" else "直输") { b.modifiers(); b.direct = !b.direct }
    }
    if (macros && b.writable) {
        var value by remember { mutableStateOf("") }
        AlertDialog({ macros = false }, shape = overlay, containerColor = colors.surfaceOverlay, title = { Text("本机宏 · ${p.terminalId?.takeLast(8)}") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (m in b.macros) Row {
                        TextButton({
                            macros = false
                            b.dialog = MacroConfirm(p.terminalId!!, p.leaseId!!, m)
                        }, Modifier.weight(1f)) { Text(m) }
                        TextButton({ vm.macros(b.macros - m) }) { Text("删除") }
                    }
                    OutlinedTextField(value, { value = it }, label = { Text("新增宏") })
                }
            }, confirmButton = {
                Button({ vm.macros(b.macros + value); value = "" }, shape = inset,
                    enabled = value.toByteArray().size in 1..16384) { Text("保存") }
            }, dismissButton = { OutlinedButton({ macros = false }, shape = inset) { Text("完成") } })
    }
}

@Composable
fun Editor(vm: WorkbenchViewModel, chatDrafts: MutableMap<String, String>, single: Boolean) {
    val b = vm.board
    val p = b.active
    val target = p.terminalId ?: return
    val chat = b.composerMode == ComposerMode.AGENT_CHAT
    val direct = !chat && b.direct && b.writable
    val agent = b.activeAgent
    val supported = remember { secureTerminalAvailable() }
    key(target, p.leaseId, chat, b.snapshot?.sessionId) {
        var focused by remember { mutableStateOf(false) }
        var draft by remember {
            val saved = (if (chat) chatDrafts[target] else b.draftsByTerminalId[target]).orEmpty()
            mutableStateOf(TextFieldValue(saved, TextRange(saved.length)))
        }
        val shape = RoundedCornerShape(12.dp)
        AnimatedVisibility(visible = b.keyBarExpanded) { ProgrammingKeyBar(vm) }
        Column(Modifier.fillMaxWidth().padding(6.dp).background(colors.surfaceRaised, shape)
            .border(1.dp, if (focused) colors.brandAccent else colors.borderDefault, shape).padding(horizontal = 6.dp)) {
            val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent)
            val field = Modifier.fillMaxWidth().onFocusChanged {
                focused = it.isFocused
                if (!focused) b.modifiers()
            }
            if (direct) {
                val empty = remember { TextFieldValue(" ", TextRange(1)) }
                var input by remember { mutableStateOf(empty) }
                OutlinedTextField(input, { next ->
                    if (b.active.leaseId != p.leaseId || !b.direct) return@OutlinedTextField
                    if (next.composition != null) input = next
                    else {
                        val text = next.text.removePrefix(" ")
                        when {
                            next.text.isEmpty() -> b.key(Characters("\u007f"))
                            text == "\n" -> b.key(Fixed(Key.enter))
                            text.toByteArray().size > 16384 -> b.notice = "超过 16 KiB，未发送"
                            text.any(Char::isISOControl) || text.length > 256 ->
                                b.dialog = PasteConfirm(target, p.leaseId!!, text)
                            text.isNotEmpty() -> b.key(Characters(text))
                        }
                        input = empty
                    }
                }, field.onPreviewKeyEvent { b.active.leaseId == p.leaseId && input.composition == null && b.hardware(it.nativeKeyEvent) },
                    colors = fieldColors, maxLines = 1, label = { Text("直输 · ${target.takeLast(6)}") })
            } else {
                OutlinedTextField(draft, {
                    draft = it
                    if (it.composition == null) {
                        if (chat) chatDrafts[target] = it.text else b.draft(target, it.text)
                    }
                }, field, colors = fieldColors, singleLine = single, maxLines = if (single) 1 else 3,
                    placeholder = {
                        Text(when {
                            !chat -> "终端草稿 · ${target.takeLast(6)}"
                            agent?.status == Status.blocked -> "请先处理确认请求"
                            else -> "发送给 ${agent?.name ?: agent?.provider}"
                        }, maxLines = 1)
                    })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    val canAcquire = supported && b.canWrite && !p.stale && !p.viewingHistory &&
                        p.controlState == ControlState.READ_ONLY && !vm.working
                    Box {
                        var modes by remember { mutableStateOf(false) }
                        TextButton({ modes = true }, enabled = agent != null, shape = cap,
                            contentPadding = PaddingValues(5.dp),
                            colors = ButtonDefaults.textButtonColors(containerColor = colors.surfaceSelected,
                                contentColor = colors.textPrimary)) {
                            Text(if (chat) "Agent 对话 ▾" else if (agent != null) "终端控制 ▾" else "终端控制")
                        }
                        DropdownMenu(modes && agent != null, { modes = false }) {
                            DropdownMenuItem({ Text(if (p.leaseId == null) "Agent 对话" else "释放并切换至对话") }, {
                                modes = false
                                b.setComposerMode(ComposerMode.AGENT_CHAT)
                            }, enabled = !chat)
                            DropdownMenuItem({ Text("终端控制 · 申请控制") }, {
                                modes = false
                                b.setComposerMode(ComposerMode.TERMINAL_CONTROL)
                            }, enabled = chat && canAcquire)
                        }
                    }
                    IconToggleButton(b.keyBarExpanded, { b.keyBarExpanded = it }, Modifier.size(40.dp)) {
                        Icon(Icons.Outlined.Keyboard, "键帽", tint = if (b.keyBarExpanded) colors.blocked else colors.textSecondary)
                    }
                    if (!chat) TextButton({ b.modifiers(); b.direct = !b.direct }, enabled = b.writable,
                        contentPadding = PaddingValues(4.dp)) { Text(if (direct) "改用草稿" else "直输") }
                    if (p.leaseId != null || p.controlState == ControlState.REQUESTING)
                        TextButton({ b.release() }, contentPadding = PaddingValues(4.dp)) { Text("释放") }
                }
                if (!chat && !b.writable && p.controlState == ControlState.READ_ONLY) {
                    Button({ b.acquire() }, enabled = supported && b.canWrite && !p.stale && !p.viewingHistory && !vm.working,
                        shape = inset, contentPadding = PaddingValues(8.dp)) { Text("申请控制") }
                } else if (!direct) {
                    val canSend = draft.composition == null && draft.text.toByteArray().size in 1..16384 &&
                        if (chat) b.canWrite && !vm.working && draft.text.isNotBlank() && agent?.status != Status.blocked
                        else b.writable
                    Button({
                        if (b.active.terminalId == target && b.active.leaseId == p.leaseId && draft.composition == null) {
                            if (chat && b.activeAgent == agent) vm.sendChat(draft.text)
                            else if (!chat && b.writable && b.input(draft.text)) {
                                draft = TextFieldValue()
                                b.draft(target, "")
                            }
                        }
                    }, enabled = canSend, shape = inset, contentPadding = PaddingValues(8.dp)) {
                        Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("发送")
                    }
                }
            }
        }
    }
}
