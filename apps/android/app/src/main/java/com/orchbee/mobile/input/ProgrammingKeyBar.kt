package com.orchbee.mobile.input

import android.view.KeyEvent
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
fun ProgrammingKeyBar(vm: WorkbenchViewModel, compact: Boolean) {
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
        if (!compact) button("宏") { macros = true }
        Spacer(Modifier.width(4.dp))
        button("回车") { b.key(Fixed(Key.enter)) }
        button(if (b.direct) "改用草稿" else "直输") { b.modifiers(); b.direct = !b.direct }
    }
    if (macros && !compact && b.writable) {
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
fun Editor(vm: WorkbenchViewModel, compact: Boolean = false, single: Boolean = false) {
    val b = vm.board
    val p = b.active
    val target = p.terminalId ?: return
    key(target, p.leaseId) {
        HorizontalDivider()
        Column(Modifier.background(colors.surfaceSubtle).padding(start = 6.dp, end = 6.dp, bottom = 6.dp)) {
            ProgrammingKeyBar(vm, compact)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = colors.brandAccent,
                    focusedContainerColor = colors.surfaceRaised, unfocusedContainerColor = colors.surfaceRaised)
                val field = Modifier.weight(1f).onFocusChanged { if (!it.isFocused) b.modifiers() }
                if (b.direct && b.writable) {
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
                    var draft by remember {
                        val saved = b.draftsByTerminalId[target].orEmpty()
                        mutableStateOf(TextFieldValue(saved, TextRange(saved.length)))
                    }
                    OutlinedTextField(draft, {
                        draft = it
                        if (it.composition == null) b.draft(target, it.text)
                    }, field, colors = fieldColors, singleLine = single,
                        maxLines = if (single) 1 else 3, placeholder = { Text("草稿 · ${target.takeLast(6)}") })
                    Button({
                        if (b.active.terminalId == target && b.active.leaseId == p.leaseId && b.writable) {
                            if (draft.composition == null && b.input(draft.text)) {
                                draft = TextFieldValue()
                                b.draft(target, "")
                            }
                        }
                    }, shape = inset, contentPadding = PaddingValues(8.dp), enabled = b.writable && draft.composition == null && draft.text.toByteArray().size in 1..16384) {
                        Icon(Icons.AutoMirrored.Outlined.Send, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("发送")
                    }
                }
                OutlinedButton({ b.release() }, shape = inset, contentPadding = PaddingValues(8.dp), enabled = p.leaseId != null || p.controlState == ControlState.REQUESTING) { Text("释放") }
            }
        }
    }
}
