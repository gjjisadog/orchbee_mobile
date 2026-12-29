package com.orchbee.mobile.ui

import androidx.activity.ComponentActivity
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.relocation.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import com.orchbee.mobile.foldable.Layout
import com.orchbee.mobile.input.Editor
import androidx.compose.animation.core.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.List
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
    val density = LocalDensity.current.density
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val focus = LocalFocusManager.current
    BackHandler(b.activeTab != null && vm.detail == null && b.dialog == null) {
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
        val layout = FoldableLayoutCalculator.calculate(width, height, hinge = hinge,
            leftSidebarWidthDp = b.leftSidebarWidthDp, rightSidebarWidthDp = b.rightSidebarWidthDp)
        Workbench(vm, home, credentials, layout, width)
    }
    vm.detail?.let { AgentDetailSheet(vm, it) }
    b.dialog?.let { WorkbenchDialog(vm, it) }
}

@Composable
private fun Workbench(vm: WorkbenchViewModel, home: HomeModel, credentials: Credentials, layout: Layout, width: Int) {
    val b = vm.board
    val book = layout.posture == Posture.BOOK_VERTICAL
    val flex = layout.posture == Posture.FLEX_HORIZONTAL
    val outer = layout.posture == Posture.OUTER_SINGLE
    val fallback = outer && layout.before + layout.after > 0
    val drawers = outer || flex
    var drawer by remember(drawers) { mutableStateOf<Alignment.Horizontal?>(null) }
    val chatDrafts = remember(b, b.snapshot?.sessionId) { mutableStateMapOf<String, String>() }
    val focus = LocalFocusManager.current
    LaunchedEffect(drawer) { if (drawer != null) focus.clearFocus() }
    val sides = b.visibleSidebars(layout)
    val exclusive = layout.sidebarsExclusive || book
    val left = if (sides.left) layout.leftSidebarWidthDp else 0
    val right = if (sides.right) layout.rightSidebarWidthDp else 0
    val horizontal = layout.dualPaneAllowed && (book || width - left - right >= 600)
    val mode = b.visibleMode(horizontal && (!book || left + right == 0), layout.stackedAllowed)
    val first = SplitMode.SINGLE.next(horizontal, layout.stackedAllowed)
    val spread = book && mode == SplitMode.HORIZONTAL && b.terminalVisible && left + right == 0
    fun closeDrawer() { drawer = null }
    fun toggleLeft() {
        if (drawers) drawer = if (drawer == null) Alignment.Start else null
        else b.toggleLeftSidebar(exclusive)
    }
    fun showInspector(tab: InspectorTab) {
        if (drawers) drawer = Alignment.End
        b.openRightSidebar(tab, exclusive)
    }
    fun closeInspector() {
        closeDrawer()
        b.toggleRightSidebar(exclusive)
    }
    fun split() {
        val next = mode.next(horizontal, layout.stackedAllowed)
        if (b.leftPane.terminalId == null || b.rightPane.terminalId == null) {
            if (!sides.left) toggleLeft()
            b.notice = "请在会话列表中选择另一终端的分屏按钮"
        } else {
            if (book && next == SplitMode.HORIZONTAL) {
                if (sides.left) toggleLeft()
                if (sides.right) closeInspector()
            }
            b.splitMode = next
        }
    }
    fun openSplit(id: String) {
        if (book && sides.left) toggleLeft()
        b.open(id, split = true, mode = first)
        closeDrawer()
    }
    val region = if (fallback) Modifier.offset(y = if (layout.after > layout.before) (layout.before + layout.gap).dp else 0.dp)
        .height(max(layout.before, layout.after).dp) else Modifier
    Box(region.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (left > 0) Row(Modifier.width(left.dp)) {
                Box(Modifier.weight(1f)) { SessionSidebar(vm, home, credentials, first, ::toggleLeft, ::closeDrawer, ::openSplit) }
                Grip(left, false) { b.leftSidebarWidthDp = it }
            }
            val start = if (book && !spread && right == 0) layout.before + layout.gap - left else 0
            val end = if (book && !spread && right > 0) layout.after + layout.gap - right else 0
            val controls = when {
                !spread -> Modifier
                b.activePane == PaneSlot.LEFT -> Modifier.padding(end = (layout.after + layout.gap + 4).dp)
                else -> Modifier.padding(start = (layout.before + layout.gap + 4).dp)
            }
            Column(Modifier.weight(1f).padding(start = start.dp, end = end.dp)) {
                val tab = b.activeTab
                Column(if (flex) Modifier.height((layout.before - 8).dp) else Modifier.weight(1f)) {
                    Column(controls) {
                        StageBar(b, home, sides, drawers, mode, horizontal, layout.stackedAllowed,
                            ::toggleLeft, ::split, ::showInspector, ::closeInspector)
                        if (!flex && !fallback) Banners(vm, home, credentials)
                    }
                    when (tab) {
                        is TerminalTab -> TerminalScreen(vm, layout, mode)
                        is FilePreviewTab, is DiffPreviewTab -> key(tab.key) { CodePreviewPane(vm, tab) }
                        null -> if (outer) Dashboard(vm, ::toggleLeft) else Welcome(vm) { showInspector(InspectorTab.FILES) }
                    }
                }
                if (flex) Spacer(Modifier.height((layout.gap + 8).dp))
                Column(controls.heightIn(max = if (flex) layout.after.dp else androidx.compose.ui.unit.Dp.Infinity)
                    .verticalScroll(rememberScrollState())) {
                    if (flex || fallback) Banners(vm, home, credentials)
                    if (tab is TerminalTab) {
                        vm.inlineApproval?.let { InlineApproval(vm, it) }
                        Editor(vm, chatDrafts, single = (flex || fallback) && layout.after < 192)
                    }
                }
            }
            if (right > 0) Row(Modifier.width(right.dp)) {
                Grip(right, true) { b.rightSidebarWidthDp = it }
                RightInspectorPane(vm, exclusive, ::closeInspector, ::closeDrawer)
            }
        }
        if (drawers) {
            BackHandler(drawer != null) { closeDrawer() }
            if (drawer != null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)).clickable { closeDrawer() })
            for (side in listOf(Alignment.Start, Alignment.End)) {
                val sessions = side == Alignment.Start
                val direction = if (sessions) -1 else 1
                androidx.compose.animation.AnimatedVisibility(drawer == side,
                    Modifier.align(if (sessions) Alignment.CenterStart else Alignment.CenterEnd),
                    enter = slideInHorizontally { it * direction }, exit = slideOutHorizontally { it * direction }) {
                    val area = if (flex) Modifier.offset(y = (layout.before + layout.gap).dp / 2)
                        .height(layout.after.dp) else Modifier.fillMaxHeight()
                    Surface(area.widthIn(max = 340.dp).fillMaxWidth(.9f), color = colors.surfaceSubtle) {
                        if (sessions) SessionSidebar(vm, home, credentials, first, ::closeDrawer, ::closeDrawer, ::openSplit)
                        else RightInspectorPane(vm, false, ::closeInspector, ::closeDrawer)
                    }
                }
            }
        }
    }
}

@Composable
private fun Grip(width: Int, right: Boolean, resize: (Int) -> Unit) {
    val current by rememberUpdatedState(width)
    Box(Modifier.width(6.dp).fillMaxHeight().background(colors.surfaceSubtle).pointerInput(right) {
        var size = 0f
        detectHorizontalDragGestures(onDragStart = { size = current.toFloat() }) { change, dx ->
            change.consume()
            size += (if (right) -dx else dx) / density
            resize(size.roundToInt())
        }
    }, contentAlignment = Alignment.Center) {
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.borderSubtle))
        Box(Modifier.width(3.dp).height(36.dp).background(colors.borderStrong, cap))
    }
}

@Composable
private fun ConnectionDot(b: WorkbenchController) {
    when (b.connectionState) {
        ConnectionState.CONNECTED -> Dot(colors.done, "在线")
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> Dot(colors.blocked, "连接中")
        else -> Dot(colors.error, "离线")
    }
}

@Composable
private fun StageBar(b: WorkbenchController, home: HomeModel, sides: SidebarVisibility, drawers: Boolean,
                     mode: SplitMode, horizontal: Boolean, stacked: Boolean, left: () -> Unit, split: () -> Unit,
                     inspect: (InspectorTab) -> Unit, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(40.dp).background(colors.surfaceSubtle), verticalAlignment = Alignment.CenterVertically) {
        if (!sides.left) {
            Box {
                Tool(if (drawers) Icons.Outlined.Menu else Icons.AutoMirrored.Outlined.ViewSidebar, "展开会话栏", click = left)
                if (b.snapshot?.agents?.any { it.status == Status.blocked } == true)
                    Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { Dot(colors.blocked, "等待确认") }
            }
            ConnectionDot(b)
            Spacer(Modifier.width(6.dp))
        }
        if (b.openTabs.isEmpty()) Line(if (drawers) home.vault.active?.label.orEmpty() else "工作台", Modifier.weight(1f), true)
        else {
            val scroll = rememberScrollState()
            Row(Modifier.weight(1f).horizontalScroll(scroll)) {
                for (tab in b.openTabs) key(tab.key) {
                    val active = b.activeTabKey == tab.key
                    val (icon, title) = when (tab) {
                        is TerminalTab -> Icons.Outlined.Terminal to tab.title
                        is FilePreviewTab -> Icons.Outlined.Code to tab.path.substringAfterLast('/')
                        is DiffPreviewTab -> Icons.Outlined.Difference to tab.path.substringAfterLast('/')
                    }
                    val accent = colors.brandAccent
                    val requester = remember { BringIntoViewRequester() }
                    LaunchedEffect(active, scroll.viewportSize) { if (active && scroll.viewportSize > 0) requester.bringIntoView() }
                    Row(Modifier.bringIntoViewRequester(requester).fillMaxHeight()
                        .background(if (active) colors.surfaceSelected else colors.surfaceSubtle)
                        .drawBehind { if (active) drawLine(accent, Offset(0f, size.height - 1.dp.toPx()),
                            Offset(size.width, size.height - 1.dp.toPx()), 2.dp.toPx()) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.fillMaxHeight().selectable(active, role = Role.Tab) { b.selectTab(tab.key) }
                            .padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(icon, null, Modifier.size(16.dp), if (active) colors.textPrimary else colors.textMuted)
                            Line(title, Modifier.widthIn(max = 116.dp), active)
                        }
                        IconButton({ b.closeTab(tab.key) }, Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Close, "关闭标签 $title", Modifier.size(15.dp), colors.textSecondary)
                        }
                    }
                }
            }
        }
        if (drawers) Tool(Icons.Outlined.FolderOpen, "工作区面板") { inspect(b.rightInspectorTab) }
        else {
            if (b.terminalVisible && (horizontal || stacked)) {
                val (icon, label) = when (mode.next(horizontal, stacked)) {
                    SplitMode.HORIZONTAL -> Icons.Outlined.ViewColumn to "左右分屏"
                    SplitMode.VERTICAL -> Icons.Outlined.Splitscreen to "上下分屏"
                    SplitMode.SINGLE -> Icons.Outlined.CropSquare to "单栏"
                }
                Tool(icon, label, click = split)
            }
            InspectorTools(b.rightInspectorTab.takeIf { sides.right }) {
                if (sides.right && it == b.rightInspectorTab) close() else inspect(it)
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun Welcome(vm: WorkbenchViewModel, files: () -> Unit) {
    val b = vm.board
    val agents = b.snapshot?.agents.orEmpty().filter { it.terminalId in b.workspace }
    val candidate = agents.firstOrNull { it.status == Status.blocked } ?: agents.maxByOrNull { b.changedAt[it.terminalId] ?: 0 }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp).background(colors.surfaceRaised, overlay)
            .border(1.dp, colors.borderDefault, overlay).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OrchbeeMark(Modifier.size(44.dp), true)
            Text(if (b.online) "选择会话或文件" else "等待同步…", style = MaterialTheme.typography.titleMedium)
            if (candidate != null) Button({ b.open(candidate.terminalId) }, shape = inset) {
                Line((if (candidate.status == Status.blocked) "处理 · " else "继续 · ") + (candidate.name ?: candidate.provider))
            }
            OutlinedButton(files, shape = inset) { Text("浏览工作区文件") }
        }
    }
}

@Composable
private fun SessionSidebar(vm: WorkbenchViewModel, home: HomeModel, credentials: Credentials, first: SplitMode,
                           close: () -> Unit, opened: () -> Unit, split: (String) -> Unit) {
    val b = vm.board
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (home.connected) vm.watch(true)
    }
    var settings by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(false) }
    val choose = LocalSetAppearance.current
    var hosts by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.surfaceSubtle)) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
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
                            ConnectionDot(b)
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
            Tool(Icons.Outlined.ChevronLeft, "收起会话栏", click = close)
        }
        HorizontalDivider()
        Navigation(vm, first, Modifier.weight(1f), opened, split)
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            Tool(if (b.leftSidebarFlatMode) Icons.Outlined.AccountTree else Icons.AutoMirrored.Outlined.List,
                if (b.leftSidebarFlatMode) "完整树" else "扁平会话") { b.leftSidebarFlatMode = !b.leftSidebarFlatMode }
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
    }
}

@Composable
private fun Banners(vm: WorkbenchViewModel, home: HomeModel, credentials: Credentials) {
    val b = vm.board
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
private fun Dashboard(vm: WorkbenchViewModel, showTree: () -> Unit) {
    val b = vm.board
    val agents = b.snapshot?.agents.orEmpty()
    Box(Modifier.padding(8.dp)) {
        Segments(listOf("Agents · ${agents.size}", "Workspaces · ${b.snapshot?.workspaces.orEmpty().size}"), 0) {
            if (it == 1) showTree()
        }
    }
    if (agents.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.background(colors.surfaceRaised, card).border(1.dp, colors.borderSubtle, card).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Outlined.Terminal, null, Modifier.size(32.dp), colors.textMuted)
            Text(if (b.online) "暂无 Agent" else "等待同步…")
            Button(showTree, shape = inset) { Text("浏览工作区") }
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
        LazyVerticalGrid(GridCells.Fixed(1),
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
                items(group) { a -> AgentStatusCard(vm, a) }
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
private fun AgentStatusCard(vm: WorkbenchViewModel, a: AgentV1) {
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
            else if (a.terminalId in b.workspace)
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
private fun Navigation(vm: WorkbenchViewModel, first: SplitMode, modifier: Modifier, opened: () -> Unit, split: (String) -> Unit) {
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
    val flat = b.leftSidebarFlatMode
    val agents = b.snapshot?.agents.orEmpty()
    val byPresentation = agents.associateBy { it.presentationId }
    val urgent = agents.filter { it.status == Status.blocked || it.status == Status.error }
    Column(modifier.fillMaxWidth().padding(horizontal = 5.dp).verticalScroll(rememberScrollState())) {
        if (urgent.isNotEmpty()) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("需要关注", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                Badge(urgent.size.toString(), colors.blocked)
            }
            for (agent in urgent) Row(Modifier.fillMaxWidth().height(36.dp).clickable {
                b.open(agent.terminalId)
                opened()
            }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Dot(colors.status(agent.status), agent.status.label)
                Line(agent.name ?: agent.terminalId.takeLast(8), Modifier.weight(1f))
                Badge(agent.status.label, colors.status(agent.status))
            }
            HorizontalDivider()
        }
        Text("WORKSPACES", Modifier.padding(8.dp), color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
        for (w in b.snapshot?.workspaces.orEmpty()) {
            branch(w.label, CollectionKind.workspaces, w.workspaceId, 0)
            if (w.workspaceId in hidden) continue
            for (t in w.tabs) {
                if (!flat) branch(t.label, CollectionKind.tabs, t.tabId, 8)
                if (!flat && t.tabId in hidden) continue
                for (p in t.root.panels()) {
                    if (!flat) branch("Panel ${p.panelId.takeLast(6)}", CollectionKind.panels, p.panelId, 16)
                    if (!flat && p.panelId in hidden) continue
                    if (!flat && p.terminals.isEmpty()) Row(Modifier.guides(24).padding(start = 32.dp)) {
                        Icon(Icons.Outlined.Description, null, Modifier.size(16.dp), colors.textMuted)
                        Text("文件面板，暂不支持输入", color = colors.textMuted, fontStyle = FontStyle.Italic,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    p.terminals.forEachIndexed { i, binding ->
                        val id = binding.terminalId
                        val agent = byPresentation[binding.presentationId]
                        val selected = b.terminalVisible && id == b.active.terminalId
                        Row(Modifier.fillMaxWidth().clip(inset).then(if (selected)
                            Modifier.background(colors.surfaceSelected).stripe(colors.brandAccent) else Modifier).guides(if (flat) 8 else 24),
                            verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).height(40.dp).clickable { b.open(id); opened() }.padding(start = if (flat) 12.dp else 32.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Outlined.Terminal, if (i == 0) "主终端" else "子终端",
                                    Modifier.size(16.dp), if (i == 0) colors.textPrimary else colors.textMuted)
                                Line(agent?.name ?: id.takeLast(8), Modifier.weight(1f))
                                if (flat && agent != null) Box(Modifier.widthIn(max = 52.dp)) { ProviderBadge(agent.provider) }
                                if (agent?.status == Status.working && b.online) WorkingDot(colors.working)
                                else Dot(colors.status(agent?.status ?: Status.unknown), agent?.status?.label)
                            }
                            if (first != SplitMode.SINGLE && b.terminalVisible && id != b.active.terminalId) Tool(
                                if (first == SplitMode.HORIZONTAL) Icons.Outlined.ViewColumn else Icons.Outlined.Splitscreen,
                                "分屏打开") {
                                split(id)
                            }
                        }
                    }
                }
            }
        }
    }
}
