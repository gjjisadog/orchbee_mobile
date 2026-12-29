package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import com.orchbee.mobile.ui.theme.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*

@Composable
fun Confirm(title: String, message: String, cancel: () -> Unit, danger: Boolean = false, action: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    AlertDialog(onDismissRequest = cancel, shape = overlay, containerColor = colors.surfaceOverlay, title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            if (action != null) {
                if (danger) DangerButton(title, action = action)
                else Button(action, shape = inset) { Text(title) }
            }
        },
        dismissButton = {
            OutlinedButton(cancel, Modifier.focusRequester(focus), shape = inset) {
                Text("取消", color = colors.textPrimary)
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        })
}

@Composable
private fun DangerButton(title: String, enabled: Boolean = true, action: () -> Unit) {
    OutlinedButton(action, enabled = enabled, shape = inset, border = BorderStroke(1.dp, colors.error)) {
        Text(title, color = colors.error)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentDetailSheet(vm: WorkbenchViewModel, agent: AgentV1) {
    val b = vm.board
    val name = agent.name ?: agent.provider
    var reply by remember(agent) { mutableStateOf("") }
    var confirm by remember(agent) { mutableStateOf<Approval?>(null) }
    val valid = b.canWrite && !vm.working && vm.result == null && agent in b.snapshot?.agents.orEmpty()
    ModalBottomSheet(onDismissRequest = vm::dismiss, containerColor = colors.surfaceOverlay, shape = overlay) {
        Column(Modifier.fillMaxWidth().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().background(colors.surfaceRaised, card)
                .border(1.dp, colors.borderDefault, card).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Dot(colors.status(agent.status))
                    Line(name, Modifier.weight(1f), true)
                    ProviderBadge(agent.provider)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(agent.status.label, color = colors.textSecondary, style = MaterialTheme.typography.labelMedium)
                    Line(b.workspace[agent.terminalId].orEmpty(), Modifier.weight(1f))
                    Badge(agent.terminalId.takeLast(8))
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (agent.status == Status.blocked) {
                    val read = vm.context
                    if (read != null) {
                        Column(Modifier.fillMaxWidth().background(Color(0xFF1E1E1E), inset)
                            .border(1.dp, colors.borderDefault, inset)) {
                            Text("终端上下文 · 只读", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                color = Color(0xFFB8B8B9), style = MaterialTheme.typography.labelMedium)
                            HorizontalDivider(color = Color(0xFF333338))
                            SelectionContainer {
                                Text(read.text, Modifier.fillMaxWidth().heightIn(max = 280.dp)
                                    .verticalScroll(rememberScrollState()).padding(12.dp), fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFE4E4E6), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (read.truncated) Text("内容已截断，仅可在终端处理")
                        if (valid) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (action in ApprovalParser.actions(agent, read)) {
                                if (action.keys == listOf(Key.esc)) DangerButton(action.label) { confirm = action }
                                else Button({ confirm = action }, shape = inset) { Text(action.label) }
                            }
                        }
                    } else if (vm.result == null) Text(if (b.online) "读取问题中…" else "已过期")
                } else {
                    OutlinedTextField(reply, { reply = it }, label = { Text("完整提示") }, enabled = valid)
                    Button({ vm.submit(agent, text = reply) }, shape = inset, enabled = valid && reply.isNotBlank() &&
                        reply.toByteArray().size <= 16384) { Text("发送给 $name") }
                }
                if (vm.working) Text("正在核实并提交…")
                vm.result?.let { Text(it) }
            }
            OutlinedButton({ vm.dismiss(); b.open(agent.terminalId) }, Modifier.fillMaxWidth(), shape = inset,
                enabled = !vm.working && agent.terminalId in b.workspace) {
                Text("打开终端处理")
            }
        }
    }
    confirm?.let { a ->
        Confirm(a.label, "$name · ${agent.terminalId}\n${vm.context?.text}", { confirm = null }, danger = a.keys == listOf(Key.esc)) {
            confirm = null
            if (valid) vm.submit(agent, a)
        }
    }
}

@Composable
fun WorkbenchDialog(vm: WorkbenchViewModel, dialog: Dialog) {
    val b = vm.board
    val cancel = { b.dialog = null }
    when (dialog) {
        is TakeoverConfirm -> {
            val allowed = DeviceScope.takeover in b.scopes && b.active.sid == dialog.sid
            Confirm(if (allowed) "强制接管" else "控制权被占用",
                "${b.active.busyMessage}\n即使接管失败也可能中断原控制端", cancel,
                danger = true, action = if (!allowed) null else ({ cancel(); if (b.active.sid == dialog.sid) b.acquire(true) }))
        }
        is PasteConfirm -> Confirm("粘贴", "${dialog.target} · ${dialog.text.toByteArray().size} 字节\n${dialog.text}", cancel) {
            cancel()
            if (b.active.leaseId == dialog.lease && b.active.terminalId == dialog.target) b.input(dialog.text)
        }
        is MacroConfirm -> Confirm("执行宏", "${dialog.target} · ${dialog.text.toByteArray().size} 字节\n${dialog.text}", cancel, danger = true) {
            cancel()
            if (b.active.leaseId == dialog.lease && b.active.terminalId == dialog.target) b.input(dialog.text)
        }
        is ClosePreviewConfirm -> Confirm("确认关闭", dialog.preview.targets.joinToString("\n") {
            "${it.kind} · ${it.label.orEmpty()} · ${it.id}"
        }, cancel, danger = true) { cancel(); vm.close(dialog) }
        is NewResourceDialog -> {
            var value by remember(dialog) { mutableStateOf(if (dialog.agent) "codex" else "") }
            var direction by remember { mutableStateOf(Direction.right) }
            val panel = dialog.kind == CollectionKind.panels && !dialog.agent
            AlertDialog(cancel, shape = overlay, containerColor = colors.surfaceOverlay, title = { Text(when {
                dialog.agent -> "启动 Agent"
                panel -> "拆分面板"
                dialog.kind == CollectionKind.tabs -> "新建 Tab"
                else -> "新建工作区"
            }) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    dialog.parent?.let { Text("目标 $it") }
                    when {
                        panel -> for (d in Direction.entries) TextButton({ direction = d }) {
                            Text(if (direction == d) "✓ $d" else d.name)
                        }
                        else -> {
                            OutlinedTextField(value, { value = it }, singleLine = true,
                                label = { Text(if (dialog.agent) "主机允许的程序名" else "名称") })
                            if (dialog.agent) Text("默认支持 codex、claude、agy、gemini、opencode")
                        }
                    }
                }
            }, confirmButton = {
                Button({ cancel(); vm.create(dialog, value, direction) }, shape = inset,
                    enabled = b.canManage && !vm.working && (panel || value.isNotBlank())) { Text("确认") }
            }, dismissButton = { OutlinedButton(cancel, shape = inset) { Text("取消", color = colors.textPrimary) } })
        }
    }
}

@Composable
internal fun InlineApproval(vm: WorkbenchViewModel, state: InlineApprovalState) {
    val b = vm.board
    var confirm by remember(state) { mutableStateOf<Approval?>(null) }
    val valid = b.canWrite && !vm.working && b.active.leaseId == null &&
        b.active.controlState != ControlState.REQUESTING && b.activeAgent == state.agent
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp)
        .background(colors.blocked.copy(alpha = .09f), inset).stripe(colors.blocked).padding(horizontal = 10.dp, vertical = 5.dp)) {
        val summary = remember(state) {
            val text = state.context?.text.orEmpty().trimEnd()
            if (state.actions.isEmpty()) text.substringAfterLast('\n')
            else text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("$ ") }
        }
        Line(state.error ?: if (state.loading) "正在读取确认请求…" else "等待确认 · ${summary.orEmpty()}", bold = true)
        if (state.actions.isEmpty() && !state.loading)
            Text("未知确认提示，请申请控制后在终端处理", style = MaterialTheme.typography.bodySmall)
        else if (state.actions.isNotEmpty() && !valid && b.active.leaseId != null) Hint("请先释放控制权或在终端处理")
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (action in state.actions) {
                if (action.keys == listOf(Key.esc)) DangerButton(action.label, valid) { confirm = action }
                else Button({ confirm = action }, enabled = valid, shape = inset) { Text(action.label) }
            }
        }
    }
    confirm?.let { action ->
        Confirm(action.label, "${state.agent.terminalId}\n${state.context?.text}", { confirm = null },
            danger = action.keys == listOf(Key.esc)) {
            confirm = null
            if (valid && vm.inlineApproval === state) vm.submitInline(state, action)
        }
    }
}
