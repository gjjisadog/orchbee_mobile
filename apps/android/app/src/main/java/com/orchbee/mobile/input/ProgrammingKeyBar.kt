package com.orchbee.mobile.input

import android.view.KeyEvent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
        TextButton({ if (b.active.leaseId == p.leaseId && b.writable) action() }, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
            contentDescription = label
            selected = active
        }, enabled = b.writable, contentPadding = PaddingValues(4.dp)) { Text(if (active) "✓$label" else label) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        button("Esc") { b.key(Fixed(Key.esc)) }
        button("Tab") { b.key(Fixed(Key.tab)) }
        button("Ctrl", b.ctrl) { b.modifiers(true) }
        button("Alt", b.alt) { b.modifiers(false) }
        button("←") { b.key(Fixed(Key.left)) }
        button("↑") { b.key(Fixed(Key.up)) }
        button("↓") { b.key(Fixed(Key.down)) }
        button("→") { b.key(Fixed(Key.right)) }
        button("Ctrl+C") { b.key(Fixed(Key.ctrlC)) }
        button("粘贴") {
            val text = clipboard.getText()?.text.orEmpty()
            if (text.toByteArray().size !in 1..16384) b.notice = "剪贴板为空或超过 16 KiB，未发送"
            else b.dialog = PasteConfirm(p.terminalId!!, p.leaseId!!, text)
        }
        if (!compact) button("宏") { macros = true }
        button("回车") { b.key(Fixed(Key.enter)) }
        button(if (b.direct) "改用草稿" else "直输") { b.modifiers(); b.direct = !b.direct }
    }
    if (macros && !compact && b.writable) {
        var value by remember { mutableStateOf("") }
        AlertDialog({ macros = false }, title = { Text("本机宏 · ${p.terminalId?.takeLast(8)}") },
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
                TextButton({ vm.macros(b.macros + value); value = "" },
                    enabled = value.toByteArray().size in 1..16384) { Text("保存") }
            }, dismissButton = { TextButton({ macros = false }) { Text("完成") } })
    }
}

@Composable
fun Editor(vm: WorkbenchViewModel, compact: Boolean = false, single: Boolean = false) {
    val b = vm.board
    val p = b.active
    val target = p.terminalId ?: return
    key(target, p.leaseId) {
        ProgrammingKeyBar(vm, compact)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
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
                    maxLines = 1, label = { Text("直输 · ${target.takeLast(6)}") })
            } else {
                var draft by remember {
                    val saved = b.draftsByTerminalId[target].orEmpty()
                    mutableStateOf(TextFieldValue(saved, TextRange(saved.length)))
                }
                OutlinedTextField(draft, {
                    draft = it
                    if (it.composition == null) b.draft(target, it.text)
                }, field, singleLine = single,
                    maxLines = if (single) 1 else 3, placeholder = { Text("草稿 · ${target.takeLast(6)}") })
                TextButton({
                    if (b.active.terminalId == target && b.active.leaseId == p.leaseId && b.writable) {
                        if (draft.composition == null && b.input(draft.text)) {
                            draft = TextFieldValue()
                            b.draft(target, "")
                        }
                    }
                }, enabled = b.writable && draft.composition == null && draft.text.toByteArray().size in 1..16384) { Text("发送") }
            }
            TextButton({ b.release() }, enabled = p.leaseId != null || p.controlState == ControlState.REQUESTING) { Text("释放") }
        }
    }
}
