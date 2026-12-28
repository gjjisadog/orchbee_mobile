package com.orchbee.mobile.ui

import androidx.activity.ComponentActivity
import androidx.compose.animation.core.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ViewSidebar
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import com.orchbee.mobile.ui.theme.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import android.os.Build
import android.content.Intent
import android.provider.Settings
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.window.layout.*
import com.orchbee.mobile.foldable.*
import com.orchbee.mobile.net.*
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.state.*
import java.text.DateFormat
import java.util.Date
import kotlin.math.*

private fun time(ms: Long) = if (ms == 0L) "未同步" else DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))

@Composable
fun ConnectedHomeShell(credentials: Credentials, home: HomeModel, vm: WorkbenchViewModel, activity: ComponentActivity) {
    LaunchedEffect(credentials) { vm.bind(credentials) }
    if (vm.bound !== credentials) return
    val b = vm.board
    val hostId = home.vault.activeId ?: return
    DisposableEffect(activity, home.connected, credentials) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (home.connected) vm.start(credentials, { home.synced(hostId) }) {
                    if (home.vault.activeId == hostId) home.remove(false, "主机授权已失效，请重新配对。")
                }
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
        it.isSeparating && it.state == FoldingFeature.State.HALF_OPENED }
    val feature = horizontal ?: features.firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }
    var dashboardTree by remember { mutableStateOf(true) }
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
            FoldableLayoutCalculator.hinge(floor(start / density).toInt(), ceil(end / density).toInt(),
                horizontal != null, feature.isSeparating)
        }
        val width = maxWidth.value.toInt()
        val height = maxHeight.value.toInt()
        SideEffect { b.inner = width >= 600 }
        val layout = FoldableLayoutCalculator.calculate(width, height, 0, hinge)
        val book = layout.posture == Posture.BOOK_VERTICAL
        val expanded = book || layout.posture == Posture.INNER_EXPANDED
        val stacked = layout.stackedAllowed
        val first = SplitMode.SINGLE.next(layout.dualPaneAllowed, stacked)
        val mode = b.visibleMode(layout.dualPaneAllowed, stacked)
        val tree = if (b.terminalVisible) b.tree else dashboardTree
        val header: @Composable () -> Unit = {
            Header(credentials, home, vm, expanded, tree, mode.next(layout.dualPaneAllowed, stacked)) {
                if (b.terminalVisible) b.tree = !b.tree else dashboardTree = !dashboardTree
            }
        }
        if (b.terminalVisible) {
            val sidebar = when {
                !tree || !expanded -> 0
                book && mode == SplitMode.SINGLE -> layout.before
                layout.dockTree -> 248
                else -> 0
            }
            val drawer = expanded && tree && sidebar == 0
            TerminalScreen(vm, layout, mode, sidebar, header)
            if (drawer) {
                BackHandler { b.tree = false }
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .32f))
                    .clickable(onClickLabel = "关闭导航树") { b.tree = false })
            }
            if (sidebar > 0 || drawer) Navigation(vm, first,
                Modifier.width(if (book) layout.before.dp else 248.dp), drawer)
        } else {
            val second = layout.after > layout.before
            val region = when {
                book -> Modifier.padding(start = (layout.before + layout.gap).dp)
                horizontal != null -> Modifier.offset(y = if (second) (layout.before + layout.gap).dp else 0.dp)
                    .height(max(layout.before, layout.after).dp)
                expanded && tree -> Modifier.padding(start = 248.dp)
                else -> Modifier
            }
            if (expanded && tree) Navigation(vm, first, Modifier.width(if (book) layout.before.dp else 248.dp))
            Column(region.fillMaxSize()) {
                header()
                Dashboard(vm, first, expanded) { dashboardTree = true }
            }
        }
    }
    vm.detail?.let { AgentDetailSheet(vm, it) }
    b.dialog?.let { WorkbenchDialog(vm, it) }
}

@Composable
private fun Header(credentials: Credentials, home: HomeModel, vm: WorkbenchViewModel, expanded: Boolean,
                   tree: Boolean, next: SplitMode, toggleTree: () -> Unit) {
    val b = vm.board
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (home.connected) vm.watch(true)
    }
    var settings by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    val choose = LocalSetAppearance.current
    var hosts by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(49.dp).background(colors.surfaceSubtle),
        verticalAlignment = Alignment.CenterVertically) {
        if (b.terminalVisible) Tool(Icons.AutoMirrored.Outlined.ArrowBack, "看板", click = b::back)
        if (expanded) Tool(if (tree) Icons.AutoMirrored.Outlined.ViewSidebar else Icons.Outlined.Menu,
            if (tree) "收起树" else "导航树", click = toggleTree)
        Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            HostMenu(home, vm, hosts) { hosts = false }
            Row(Modifier.widthIn(max = 280.dp).fillMaxWidth().height(43.dp).clip(card)
                .background(colors.surfaceRaised).border(1.dp, colors.borderDefault, card)
                .clickable(enabled = !home.busy, onClickLabel = "已配对主机") { hosts = true }
                .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                OrchbeeMark(Modifier.size(22.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Line(home.vault.active?.label.orEmpty(), Modifier.weight(1f, fill = false), true)
                        Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp), colors.textMuted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        when (b.connectionState) {
                            ConnectionState.CONNECTED -> Dot(colors.done, "在线")
                            ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> Dot(colors.blocked, "连接中")
                            else -> Dot(colors.error, "离线")
                        }
                        val ca = credentials.tlsMode == TlsMode.ca
                        val tint = if (ca) colors.ca else colors.blocked
                        Text(if (ca) "CA" else "SPKI", Modifier.background(tint.copy(alpha = .12f), cap)
                            .padding(horizontal = 4.dp), color = tint, fontSize = 10.sp, lineHeight = 13.sp,
                            fontFamily = FontFamily.Monospace, maxLines = 1)
                        Text(time(b.lastSyncAt), style = MaterialTheme.typography.labelSmall, color = colors.textMuted, maxLines = 1)
                    }
                }
            }
        }
        if (b.terminalVisible && expanded && b.rightPane.terminalId == null && next != SplitMode.SINGLE) {
            Tool(if (next == SplitMode.HORIZONTAL) Icons.Outlined.ViewColumn else Icons.Outlined.Splitscreen,
                "选择分屏终端") { b.tree = true }
        } else if (b.terminalVisible && expanded) {
            when (next) {
                SplitMode.HORIZONTAL -> Tool(Icons.Outlined.ViewColumn, "左右分屏") { b.splitMode = next }
                SplitMode.VERTICAL -> Tool(Icons.Outlined.Splitscreen, "上下分屏") { b.splitMode = next }
                SplitMode.SINGLE -> if (b.splitMode != SplitMode.SINGLE)
                    Tool(Icons.Outlined.CropSquare, "单栏") { b.splitMode = next }
            }
        }
        Tool(Icons.Outlined.Add, "新建", b.canManage && !vm.working) { b.dialog = NewResourceDialog() }
        Tool(Icons.Outlined.Refresh, "刷新", b.online, vm::refresh)
        Box {
            Tool(Icons.Outlined.Settings, "设置") { settings = true }
            DropdownMenu(settings, { settings = false; appearance = false }, containerColor = colors.surfaceOverlay) {
                DropdownMenuItem({ Text("外观主题") }, { appearance = !appearance },
                    leadingIcon = { Icon(Icons.Outlined.Palette, null) },
                    trailingIcon = { Text(LocalAppearance.current.label, color = colors.textSecondary) })
                if (appearance) for (mode in Appearance.entries) {
                    DropdownMenuItem({ Text(mode.label) }, {
                        choose(mode)
                        settings = false
                        appearance = false
                    }, leadingIcon = {
                        if (mode == LocalAppearance.current) Icon(Icons.Outlined.Check, "当前主题")
                    })
                }
                HorizontalDivider()
                MenuSection("通知与后台")
                DropdownMenuItem({ Text("后台持续监看") }, {
                    settings = false
                    if (!vm.watching && android.os.Build.VERSION.SDK_INT >= 33)
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else vm.watch(!vm.watching)
                }, leadingIcon = { Icon(Icons.Outlined.Notifications, null) }, trailingIcon = { Switch(vm.watching, null) }, enabled = home.connected)
                DropdownMenuItem({ Text("系统电池与应用设置") }, {
                    settings = false
                    try {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)))
                    } catch (_: android.content.ActivityNotFoundException) {
                        b.notice = "请在系统设置中打开 Orchbee 应用详情"
                    }
                }, leadingIcon = { Icon(Icons.Outlined.BatterySaver, null) })
                Text(DeviceGuidance.backgroundHint(Build.BRAND), Modifier.padding(horizontal = 16.dp), color = colors.textMuted,
                    style = MaterialTheme.typography.bodySmall)
                DropdownMenuItem({ Text("仅提醒阻塞和错误") }, {
                    vm.preferences(!vm.urgentOnly, vm.quiet)
                }, leadingIcon = { Icon(Icons.Outlined.PriorityHigh, null) }, trailingIcon = { Switch(vm.urgentOnly, null) })
                DropdownMenuItem({ Text("夜间静默 22:00–08:00") }, {
                    vm.preferences(vm.urgentOnly, !vm.quiet)
                }, leadingIcon = { Icon(Icons.Outlined.Bedtime, null) }, trailingIcon = { Switch(vm.quiet, null) })
                HorizontalDivider()
                MenuSection("连接")
                DropdownMenuItem({ Text(if (home.connected) "断开" else "重新连接") }, {
                    settings = false
                    home.connected = !home.connected
                }, enabled = !home.busy, leadingIcon = { Icon(Icons.Outlined.PowerSettingsNew, null) })
                DropdownMenuItem({ Text("已配对主机") }, {
                    settings = false
                    hosts = true
                }, enabled = !home.busy, leadingIcon = { Icon(Icons.Outlined.Dns, null) })
            }
        }
    }
    HorizontalDivider()
    if (home.connected && !b.online) VpnBanner(credentials.origin)
    if (!home.connected) Row(Modifier.fillMaxWidth().background(colors.surfaceRaised).stripe(colors.blocked)
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), colors.blocked)
        Line("已断开连接", Modifier.weight(1f))
        OutlinedButton({ home.connected = true }, enabled = !home.busy, shape = inset) { Text("重连") }
    }
    (b.notice ?: home.notice)?.takeUnless { it == ConnectionDiagnostics.vpnHint }?.let { msg ->
        Notice(msg) { b.notice = null; home.notice = null }
    }
}

@Composable
private fun MenuSection(title: String) {
    Text(title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = colors.textMuted,
        style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun HostMenu(home: HomeModel, vm: WorkbenchViewModel, expanded: Boolean, dismiss: () -> Unit) {
    val active = home.vault.active ?: return
    var rename by remember { mutableStateOf<String?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    DropdownMenu(expanded, dismiss, containerColor = colors.surfaceOverlay) {
        MenuSection("已配对主机")
        for (host in home.vault.profiles) {
            DropdownMenuItem({
                Column {
                    Line(host.label, bold = host.id == active.id)
                    Text(host.origin.removePrefix("https://"), color = colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }, {
                dismiss()
                if (host.id != active.id) {
                    vm.stop()
                    home.select(host.id)
                }
            }, enabled = !home.busy, leadingIcon = {
                if (host.id == active.id) Icon(Icons.Outlined.CheckCircle, "当前主机", tint = colors.ca)
                else Icon(Icons.Outlined.Dns, null)
            }, trailingIcon = {
                if (host.tlsMode == TlsMode.ca) Badge("CA", colors.ca) else Badge("SPKI", colors.blocked)
            })
        }
        HorizontalDivider()
        DropdownMenuItem({ Text("添加新主机") }, { dismiss(); home.addHost() }, leadingIcon = { Icon(Icons.Outlined.Add, null) })
        DropdownMenuItem({ Text("重命名主机") }, { dismiss(); rename = active.label }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
        HorizontalDivider()
        for (action in listOf("撤销主机授权", "仅移除本机记录")) {
            DropdownMenuItem({ Text(action, color = colors.error) }, { dismiss(); confirmation = action },
                leadingIcon = { Icon(Icons.Outlined.RemoveCircleOutline, null, tint = colors.error) })
        }
    }
    rename?.let { value ->
        AlertDialog({ rename = null }, shape = overlay, containerColor = colors.surfaceOverlay, title = { Text("重命名主机") }, text = {
            OutlinedTextField(value, { rename = it }, singleLine = true, label = { Text("主机备注名") })
        }, confirmButton = {
            Button({ home.rename(value); rename = null }, shape = inset, enabled = validHostLabel(value.trim())) { Text("保存") }
        }, dismissButton = { OutlinedButton({ rename = null }, shape = inset) { Text("取消", color = colors.textPrimary) } })
    }
    confirmation?.let { title ->
        val revoke = title == "撤销主机授权"
        val effect = if (revoke) "撤销后需要重新配对。" else "主机端授权仍然有效，请另行撤销。"
        Confirm(title, "${active.label} · ${active.origin}\n$effect", { confirmation = null }, danger = true) {
            confirmation = null
            vm.stop()
            home.remove(revoke)
        }
    }
}

@Composable
internal fun Tool(icon: ImageVector, label: String, enabled: Boolean = true, click: () -> Unit) {
    IconButton(click, Modifier.size(40.dp), enabled) {
        Icon(icon, label, Modifier.size(20.dp))
    }
}

@Composable
internal fun Line(text: String, modifier: Modifier = Modifier, bold: Boolean = false) {
    Text(text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
}

@Composable
internal fun Notice(message: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(colors.surfaceRaised).stripe(colors.error),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Info, null, Modifier.padding(start = 12.dp).size(18.dp), colors.error)
        Text(message, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
        Tool(Icons.Outlined.Close, "关闭提示", click = close)
    }
}

internal fun Modifier.stripe(color: androidx.compose.ui.graphics.Color, width: Int = 3) = drawBehind {
    drawRect(color, size = androidx.compose.ui.geometry.Size(width.dp.toPx(), size.height))
}

internal val Status.label get() = when (this) {
    Status.blocked -> "等待确认"
    Status.working -> "运行中"
    Status.done -> "已完成"
    Status.error -> "出错"
    Status.idle -> "空闲"
    Status.unknown -> "未知"
}

@Composable
private fun Dashboard(vm: WorkbenchViewModel, first: SplitMode, expanded: Boolean, showTree: () -> Unit) {
    val b = vm.board
    val agents = b.snapshot?.agents.orEmpty()
    var nav by remember { mutableStateOf(false) }
    if (!expanded) Box(Modifier.padding(10.dp)) {
        Segments(listOf("Agents · ${agents.size}", "Workspaces · ${b.snapshot?.workspaces.orEmpty().size}"),
            if (nav) 1 else 0) { nav = it == 1 }
    }
    if (!expanded && nav) Navigation(vm, first, Modifier.fillMaxWidth())
    else if (agents.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.background(colors.surfaceRaised, card).border(1.dp, colors.borderSubtle, card).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Terminal, null, Modifier.size(32.dp), colors.textMuted)
            Text(if (b.online) "暂无 Agent" else "等待同步…")
            Button({ if (expanded) showTree() else nav = true }, shape = inset) { Text("浏览工作区") }
        }
    } else Column {
        val groups = agents.groupBy { it.status }
        var filter by remember(b) { mutableStateOf<Status?>(null) }
        LaunchedEffect(groups.keys) { if (filter !in groups.keys) filter = null }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (status in statusOrder) {
                val count = groups[status]?.size ?: continue
                val selected = filter == status
                val tint = colors.status(status)
                Row(Modifier.clip(inset).toggleable(selected) { filter = if (it) status else null }
                    .padding(vertical = 4.dp).background(if (selected) colors.surfaceSelected else colors.surfaceRaised, inset)
                    .border(1.dp, if (selected) colors.brandAccent else colors.borderDefault, inset)
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Dot(tint)
                    Text("$count ${status.label}", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        BoxWithConstraints {
            LazyVerticalGrid(GridCells.Fixed(if (expanded && maxWidth >= 560.dp) 2 else 1),
                contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (status in statusOrder) {
                    if (filter != null && filter in groups.keys && filter != status) continue
                    val group = groups[status]?.sortedByDescending { b.changedAt[it.terminalId] } ?: continue
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Dot(colors.status(status))
                            Text(status.label, style = MaterialTheme.typography.labelLarge)
                            Badge(group.size.toString())
                        }
                    }
                    items(group) { a -> AgentStatusCard(vm, a, expanded) }
                }
            }
        }
    }
}

@Composable
private fun WorkingDot(tint: Color) {
    val pulse = rememberInfiniteTransition(label = "working")
    val alpha = pulse.animateFloat(.55f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "opacity")
    Canvas(Modifier.size(8.dp)) { drawCircle(tint, alpha = alpha.value) }
}

@Composable
private fun AgentStatusCard(vm: WorkbenchViewModel, a: AgentV1, expanded: Boolean) {
    val b = vm.board
    val tint = colors.status(a.status)
    val urgent = a.status == Status.blocked || a.status == Status.error
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(colors.surfaceRaised)
        .then(if (a.status == Status.blocked) Modifier.background(tint.copy(alpha = .06f)) else Modifier)
        .border(1.dp, if (urgent) tint.copy(alpha = .35f) else colors.borderDefault, shape)
        .then(if (urgent) Modifier.stripe(tint) else Modifier)
        .clickable { vm.inspect(a) }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (a.status == Status.working && b.online) WorkingDot(tint) else Dot(tint)
            Line(a.name ?: a.terminalId.takeLast(8), Modifier.weight(1f), true)
            ProviderBadge(a.provider)
            Text(time(b.changedAt[a.terminalId] ?: 0), style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            if (a.status == Status.blocked) Text("处理", color = tint, style = MaterialTheme.typography.labelMedium)
            else if (expanded && a.terminalId in b.workspace)
                Tool(Icons.Outlined.Terminal, "打开终端", !vm.working) { b.open(a.terminalId) }
            else Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), colors.textMuted)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(b.workspace[a.terminalId].orEmpty(), Modifier.weight(1f), color = colors.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(a.terminalId.takeLast(8), fontFamily = FontFamily.Monospace, color = colors.textMuted,
                style = MaterialTheme.typography.labelSmall)
            if (!b.online) Badge("已过期")
            Badge(a.status.label, if (a.status == Status.idle) colors.textSecondary else tint)
        }
    }
}

@Composable
private fun Navigation(vm: WorkbenchViewModel, first: SplitMode, modifier: Modifier, drawer: Boolean = false) {
    val b = vm.board
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    val guide = colors.borderDefault
    fun Modifier.guides(indent: Int) = drawBehind {
        for (level in 8..indent step 8) {
            val x = level.dp.toPx()
            drawLine(guide, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
    }
    @Composable fun branch(label: String, kind: CollectionKind, id: String, indent: Int) {
        var menu by remember(id) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().guides(indent).padding(start = indent.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(40.dp).clickable {
                hidden = if (id in hidden) hidden - id else hidden + id
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(if (id in hidden) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore,
                    if (id in hidden) "展开" else "收起", Modifier.size(16.dp))
                Icon(when (kind) {
                    CollectionKind.workspaces -> Icons.Outlined.Folder
                    CollectionKind.tabs -> Icons.Outlined.Tab
                    else -> Icons.Outlined.Terminal
                }, null, Modifier.size(16.dp), colors.textSecondary)
                Line(label, bold = indent == 0)
            }
            Box {
                Tool(Icons.Outlined.MoreHoriz, "管理 $label", b.canManage && !vm.working) { menu = true }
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
    val edge = colors.borderSubtle
    Column(modifier.fillMaxHeight().background(colors.surfaceSubtle).drawBehind {
        drawRect(edge, androidx.compose.ui.geometry.Offset(size.width - 1.dp.toPx(), 0f),
            androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height))
    }.padding(horizontal = 6.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("WORKSPACES", Modifier.weight(1f).padding(start = 8.dp), color = colors.textMuted,
                style = MaterialTheme.typography.labelMedium)
            Tool(Icons.Outlined.Add, "新建工作区", b.canManage && !vm.working) { b.dialog = NewResourceDialog() }
        }
        for (w in b.snapshot?.workspaces.orEmpty()) {
            branch(w.label, CollectionKind.workspaces, w.workspaceId, 0)
            if (w.workspaceId in hidden) continue
            for (t in w.tabs) {
                branch(t.label, CollectionKind.tabs, t.tabId, 8)
                if (t.tabId in hidden) continue
                for (p in t.root.panels()) {
                    branch("Panel ${p.panelId.takeLast(6)}", CollectionKind.panels, p.panelId, 16)
                    if (p.panelId in hidden) continue
                    if (p.terminals.isEmpty()) Row(Modifier.guides(24).padding(start = 32.dp)) {
                        Icon(Icons.Outlined.Description, null, Modifier.size(16.dp), colors.textMuted)
                        Text("文件面板，暂不支持输入", color = colors.textMuted, fontStyle = FontStyle.Italic,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    p.terminals.forEachIndexed { i, binding ->
                        val id = binding.terminalId
                        val agent = b.snapshot?.agents?.find { it.presentationId == binding.presentationId }
                        val selected = id == b.active.terminalId
                        Row(Modifier.fillMaxWidth().clip(inset).then(if (selected)
                            Modifier.background(colors.surfaceSelected).stripe(colors.brandAccent) else Modifier).guides(24),
                            verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).height(40.dp).clickable { b.open(id); if (drawer) b.tree = false }.padding(start = 32.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Outlined.Terminal, if (i == 0) "主终端" else "子终端",
                                    Modifier.size(16.dp), if (i == 0) colors.textPrimary else colors.textMuted)
                                Line(agent?.name ?: id.takeLast(8), Modifier.weight(1f))
                                Dot(colors.status(agent?.status ?: Status.unknown), agent?.status?.label)
                            }
                            if (first != SplitMode.SINGLE && b.active.terminalId != null) Tool(
                                if (first == SplitMode.HORIZONTAL) Icons.Outlined.ViewColumn else Icons.Outlined.Splitscreen,
                                "分屏打开") {
                                b.tree = false
                                b.open(id, split = true, mode = first)
                            }
                        }
                    }
                }
            }
        }
    }
}
