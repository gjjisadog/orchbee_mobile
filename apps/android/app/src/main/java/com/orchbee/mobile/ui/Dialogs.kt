package com.orchbee.mobile.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.unit.dp
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*

@Composable
fun Confirm(title: String, message: String, cancel: () -> Unit, action: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    AlertDialog(onDismissRequest = cancel, title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { if (action != null) TextButton(action) { Text(title) } },
        dismissButton = {
            TextButton(cancel, Modifier.focusRequester(focus)) { Text("取消") }
            LaunchedEffect(Unit) { focus.requestFocus() }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentDetailSheet(vm: WorkbenchViewModel, agent: AgentV1) {
    val b = vm.board
    val name = agent.name ?: agent.provider
    var reply by remember(agent) { mutableStateOf("") }
    var confirm by remember(agent) { mutableStateOf<Approval?>(null) }
    val valid = b.canWrite && !vm.working && vm.result == null && agent in b.snapshot?.agents.orEmpty()
    ModalBottomSheet(onDismissRequest = vm::dismiss) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("$name · ${agent.status} · ${agent.terminalId.takeLast(8)}", style = MaterialTheme.typography.titleLarge)
            if (agent.status == Status.blocked) {
                val read = vm.context
                if (read != null) {
                    SelectionContainer { Text(read.text) }
                    if (read.truncated) Text("内容已截断，仅可在终端处理")
                    if (valid) Row {
                        for (action in ApprovalParser.actions(agent, read))
                            TextButton({ confirm = action }) { Text(action.label) }
                    }
                } else if (vm.result == null) Text(if (b.online) "读取问题中…" else "已过期")
            } else {
                OutlinedTextField(reply, { reply = it }, label = { Text("完整提示") }, enabled = valid)
                Button({ vm.submit(agent, text = reply) }, enabled = valid && reply.isNotBlank() &&
                    reply.toByteArray().size <= 16384) { Text("发送给 $name") }
            }
            if (vm.working) Text("正在核实并提交…")
            vm.result?.let { Text(it) }
            TextButton({ vm.dismiss(); b.open(agent.terminalId) }, enabled = !vm.working && agent.terminalId in b.workspace) {
                Text("打开终端处理")
            }
        }
    }
    confirm?.let { a ->
        Confirm(a.label, "$name · ${agent.terminalId}\n${vm.context?.text}", { confirm = null }) {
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
                if (!allowed) null else ({ cancel(); if (b.active.sid == dialog.sid) b.acquire(true) }))
        }
        is PasteConfirm -> Confirm("粘贴", "${dialog.target} · ${dialog.text.toByteArray().size} 字节\n${dialog.text}", cancel) {
            cancel()
            if (b.active.leaseId == dialog.lease && b.active.terminalId == dialog.target) b.input(dialog.text)
        }
        is MacroConfirm -> Confirm("执行宏", "${dialog.target} · ${dialog.text.toByteArray().size} 字节\n${dialog.text}", cancel) {
            cancel()
            if (b.active.leaseId == dialog.lease && b.active.terminalId == dialog.target) b.input(dialog.text)
        }
        is ClosePreviewConfirm -> Confirm("确认关闭", dialog.preview.targets.joinToString("\n") {
            "${it.kind} · ${it.label.orEmpty()} · ${it.id}"
        }, cancel) { cancel(); vm.close(dialog) }
        is NewResourceDialog -> {
            var value by remember(dialog) { mutableStateOf(if (dialog.agent) "codex" else "") }
            var direction by remember { mutableStateOf(Direction.right) }
            val panel = dialog.kind == CollectionKind.panels && !dialog.agent
            AlertDialog(cancel, title = { Text(when {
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
                                label = { Text(if (dialog.agent) "Mac 允许的程序名" else "名称") })
                            if (dialog.agent) Text("默认支持 codex、claude、agy、gemini、opencode")
                        }
                    }
                }
            }, confirmButton = {
                TextButton({ cancel(); vm.create(dialog, value, direction) },
                    enabled = b.canManage && !vm.working && (panel || value.isNotBlank())) { Text("确认") }
            }, dismissButton = { TextButton(cancel) { Text("取消") } })
        }
    }
}
