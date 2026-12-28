package com.orchbee.mobile.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.window.layout.*
import com.orchbee.mobile.foldable.*
import com.orchbee.mobile.net.Credentials
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import java.text.DateFormat
import java.util.Date
import kotlin.math.*

private fun time(ms: Long) = if (ms == 0L) "未同步" else DateFormat.getTimeInstance().format(Date(ms))

@Composable
fun ConnectedHomeShell(credentials: Credentials, home: HomeModel, vm: WorkbenchViewModel, activity: ComponentActivity) {
    LaunchedEffect(credentials) { vm.bind(credentials) }
    if (vm.bound !== credentials) return
    val b = vm.board
    DisposableEffect(activity, home.connected, credentials) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (home.connected) vm.start(credentials) { home.expired() }
                Lifecycle.Event.ON_STOP -> if (!activity.isChangingConfigurations) vm.background()
                else -> Unit
            }
        }
        if (!home.connected) vm.stop()
        activity.lifecycle.addObserver(observer)
        onDispose {
            activity.lifecycle.removeObserver(observer)
            if (!activity.isChangingConfigurations) vm.stop()
        }
    }
    val info by remember(activity) { WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity) }
        .collectAsState(null)
    val features = info?.displayFeatures.orEmpty().filterIsInstance<FoldingFeature>()
    val horizontal = features.firstOrNull { it.orientation == FoldingFeature.Orientation.HORIZONTAL &&
        it.state == FoldingFeature.State.HALF_OPENED }
    val feature = horizontal ?: features.firstOrNull { it.orientation == FoldingFeature.Orientation.VERTICAL }
    val density = LocalDensity.current.density
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val focus = LocalFocusManager.current
    BackHandler(b.terminalVisible && vm.detail == null && b.dialog == null) {
        focus.clearFocus()
        b.back()
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().onGloballyPositioned { origin = it.positionInWindow() }) {
        val hinge = feature?.bounds?.let { r ->
            val start = if (horizontal != null) r.top - origin.y else r.left - origin.x
            val end = if (horizontal != null) r.bottom - origin.y else r.right - origin.x
            Hinge(floor(start / density).toInt(), ceil(end / density).toInt(), horizontal != null)
        }
        val sidebar = if (b.tree && b.terminalVisible) 232 else 0
        val layout = FoldableLayoutCalculator.calculate(maxWidth.value.toInt(), maxHeight.value.toInt(), sidebar, hinge)
        val canSplit = FoldableLayoutCalculator.calculate(maxWidth.value.toInt(), maxHeight.value.toInt(), 0, hinge).dualPaneAllowed
        val vertical = hinge != null && horizontal == null
        val expanded = layout.posture == Posture.INNER_EXPANDED
        val dual = b.dual && layout.dualPaneAllowed && b.rightPane.terminalId != null && b.leftPane.terminalId != null
        val header: @Composable () -> Unit = {
            Header(credentials, home, vm, expanded, layout.dualPaneAllowed)
        }
        when {
            b.terminalVisible && hinge?.horizontalHalfOpen == true -> FlexModeScreen(vm, layout)
            vertical && dual && b.terminalVisible -> Row {
                if (sidebar > 0) Navigation(vm, true, Modifier.width(sidebar.dp))
                ExpandedWorkbenchScreen(vm, true, layout.before - sidebar - 4, layout.gap + 8, header)
            }
            vertical && expanded && b.terminalVisible && b.tree && layout.before >= 200 && layout.after >= 300 -> Row {
                Navigation(vm, canSplit, Modifier.width(layout.before.dp))
                Spacer(Modifier.width(layout.gap.dp))
                Column {
                    header()
                    SingleTerminalScreen(vm)
                }
            }
            vertical || horizontal != null -> {
                val second = layout.after > layout.before
                val size = max(layout.before, layout.after).dp
                val offset = if (second) (layout.before + layout.gap).dp else 0.dp
                val area = if (vertical) Modifier.offset(x = offset).width(size).fillMaxHeight()
                    else Modifier.offset(y = offset).height(size).fillMaxWidth()
                Column(area) {
                    header()
                    if (b.terminalVisible) SingleTerminalScreen(vm) else OuterDashboardScreen(vm, layout.dualPaneAllowed)
                }
            }
            expanded && b.terminalVisible -> Row {
                if (sidebar > 0) Navigation(vm, canSplit, Modifier.width(sidebar.dp))
                ExpandedWorkbenchScreen(vm, dual, null, 8, header)
            }
            else -> Column {
                header()
                if (b.terminalVisible) SingleTerminalScreen(vm) else OuterDashboardScreen(vm, layout.dualPaneAllowed)
            }
        }
    }
    vm.detail?.let { AgentDetailSheet(vm, it) }
    b.dialog?.let { WorkbenchDialog(vm, it) }
}

@Composable
private fun Header(credentials: Credentials, home: HomeModel, vm: WorkbenchViewModel, expanded: Boolean, dualAllowed: Boolean) {
    val b = vm.board
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (home.connected) vm.watch(true)
    }
    var settings by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        if (b.terminalVisible) {
            TextButton(b::back) { Text("看板") }
            if (expanded) TextButton({ b.tree = !b.tree }) { Text(if (b.tree) "收起树" else "导航树") }
            if (dualAllowed && b.rightPane.terminalId != null)
                TextButton({ b.dual = !b.dual }) { Text(if (b.dual) "单栏" else "双栏") }
        }
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text(credentials.origin.removePrefix("https://"), style = MaterialTheme.typography.titleSmall)
            Text("● ${b.connectionState} · ${time(b.lastSyncAt)}", style = MaterialTheme.typography.labelSmall,
                color = if (b.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        TextButton(vm::refresh, enabled = b.online) { Text("刷新") }
        TextButton({ b.dialog = NewResourceDialog() }, enabled = b.canManage && !vm.working) { Text("新建") }
        Box {
            TextButton({ settings = true }) { Text("设置") }
            DropdownMenu(settings, { settings = false }) {
                DropdownMenuItem({ Text("后台持续监看") }, {
                    settings = false
                    if (!vm.watching && android.os.Build.VERSION.SDK_INT >= 33)
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else vm.watch(!vm.watching)
                }, trailingIcon = { Switch(vm.watching, null) }, enabled = home.connected)
                DropdownMenuItem({ Text("仅提醒阻塞和错误") }, {
                    vm.preferences(!vm.urgentOnly, vm.quiet)
                }, trailingIcon = { Switch(vm.urgentOnly, null) })
                DropdownMenuItem({ Text("夜间静默 22:00–08:00") }, {
                    vm.preferences(vm.urgentOnly, !vm.quiet)
                }, trailingIcon = { Switch(vm.quiet, null) })
                DropdownMenuItem({ Text(if (home.connected) "断开" else "重新连接") }, {
                    settings = false
                    home.connected = !home.connected
                }, enabled = !home.busy)
                DropdownMenuItem({ Text("撤销配对") }, { settings = false; confirmation = "撤销配对" }, enabled = !home.busy)
                if (!home.connected) DropdownMenuItem({ Text("仅清除本机凭据") }, {
                    settings = false; confirmation = "仅清除本机凭据"
                }, enabled = !home.busy)
            }
        }
    }
    (b.notice ?: home.notice)?.let { msg ->
        Text(msg, Modifier.clickable { b.notice = null; home.notice = null }.padding(horizontal = 8.dp),
            color = MaterialTheme.colorScheme.error, maxLines = 2)
    }
    confirmation?.let { title ->
        Confirm(title, if (home.connected || title == "撤销配对") "之后需要重新配对" else "Mac 授权仍然有效，请另行撤销",
            { confirmation = null }) {
            confirmation = null
            vm.stop()
            if (title == "撤销配对") home.revoke() else home.expired("已清除本机凭据，请在 Mac 上撤销旧授权。")
        }
    }
}

@Composable
fun OuterDashboardScreen(vm: WorkbenchViewModel, dualAllowed: Boolean) {
    val b = vm.board
    var nav by remember { mutableStateOf(false) }
    Row {
        TextButton({ nav = false }) { Text("Agent · ${b.snapshot?.agents.orEmpty().size}") }
        TextButton({ nav = true }) { Text("工作区 · ${b.snapshot?.workspaces.orEmpty().size}") }
    }
    if (nav) Navigation(vm, dualAllowed, Modifier.fillMaxWidth())
    else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val agents = b.snapshot?.agents.orEmpty()
        if (agents.isEmpty()) item { Text(if (b.online) "暂无 Agent，可从工作区打开终端" else "等待同步…") }
        for (status in statusOrder) {
            val group = agents.filter { it.status == status }.sortedByDescending { b.changedAt[it.terminalId] }
            if (group.isNotEmpty()) item { Text("$status · ${group.size}", style = MaterialTheme.typography.titleMedium) }
            items(group) { a ->
                Card(onClick = { vm.inspect(a) }, Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text("${b.workspace[a.terminalId]} / ${a.name ?: a.terminalId.takeLast(8)} · ${a.provider}")
                        Text("${a.status} · ${time(b.changedAt[a.terminalId] ?: 0)}" + if (!b.online) " · 已过期" else "",
                            color = if (status in listOf(Status.error, Status.blocked)) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun Navigation(vm: WorkbenchViewModel, dual: Boolean, modifier: Modifier) {
    val b = vm.board
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    @Composable fun branch(label: String, kind: CollectionKind, id: String, indent: Int) {
        var menu by remember(id) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(start = indent.dp)) {
            TextButton({ hidden = if (id in hidden) hidden - id else hidden + id }, Modifier.weight(1f)) {
                Text((if (id in hidden) "▸ " else "▾ ") + label)
            }
            Box {
                TextButton({ menu = true }, enabled = b.canManage && !vm.working) { Text("管理") }
                DropdownMenu(menu, { menu = false }) {
                    if (kind == CollectionKind.workspaces) DropdownMenuItem({ Text("新建 Tab") }, {
                        menu = false; b.dialog = NewResourceDialog(CollectionKind.tabs, id)
                    })
                    if (kind == CollectionKind.panels) {
                        DropdownMenuItem({ Text("拆分面板") }, { menu = false; b.dialog = NewResourceDialog(kind, id) })
                        DropdownMenuItem({ Text("启动 Agent") }, { menu = false; b.dialog = NewResourceDialog(kind, id, true) })
                    }
                    DropdownMenuItem({ Text("关闭预览") }, { menu = false; vm.preview(kind, id) })
                }
            }
        }
    }
    Column(modifier.fillMaxHeight().verticalScroll(rememberScrollState())) {
        for (w in b.snapshot?.workspaces.orEmpty()) {
            branch(w.label, CollectionKind.workspaces, w.workspaceId, 0)
            if (w.workspaceId in hidden) continue
            for (t in w.tabs) {
                branch(t.label, CollectionKind.tabs, t.tabId, 8)
                if (t.tabId in hidden) continue
                for (p in t.root.panels()) {
                    branch("Panel ${p.panelId.takeLast(6)}", CollectionKind.panels, p.panelId, 16)
                    if (p.panelId in hidden) continue
                    if (p.terminals.isEmpty()) Text("文件面板，暂不支持输入")
                    p.terminals.forEachIndexed { i, binding ->
                        val id = binding.terminalId
                        val agent = b.snapshot?.agents?.find { it.presentationId == binding.presentationId }
                        Row {
                            TextButton({ b.open(id) }, Modifier.weight(1f)) {
                                Text((if (i == 0) "主 " else "子 ") + (agent?.name ?: id.takeLast(8)) +
                                    (agent?.let { " · ${it.status}" } ?: ""))
                            }
                            if (dual && b.active.terminalId != null) TextButton({ b.tree = false; b.open(id, true) }) { Text("分屏打开") }
                        }
                    }
                }
            }
        }
    }
}
