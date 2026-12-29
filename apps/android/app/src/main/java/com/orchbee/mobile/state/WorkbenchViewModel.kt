package com.orchbee.mobile.state

import android.app.Application
import android.content.Intent
import android.os.SystemClock
import com.orchbee.mobile.notify.*
import java.time.LocalTime
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.orchbee.mobile.net.*
import com.orchbee.mobile.net.BridgeWsClient.State
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class WorkbenchViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("macros", 0)
    private val notifier = OrchbeeNotifier(app)
    private val service = Intent(app, WatchForegroundService::class.java)
    private val policy = NotificationPolicy()
    private var visible = false
    private var timer: Job? = null
    private var review: Pair<String, String>? = null
    var watching by mutableStateOf(false)
        private set
    var urgentOnly by mutableStateOf(prefs.getBoolean("urgent", false))
        private set
    var quiet by mutableStateOf(prefs.getBoolean("quiet", false))
        private set

    fun preferences(urgent: Boolean, night: Boolean) {
        urgentOnly = urgent
        quiet = night
        if (urgent) policy.discardDone()
        prefs.edit().putBoolean("urgent", urgent).putBoolean("quiet", night).apply()
    }

    fun watch(enable: Boolean) {
        if (enable && runner?.isActive != true) {
            board.notice = "请先重新连接，目前仅前台监看"
            return
        }
        if (!enable || !visible || !notifier.allowed()) {
            WatchForegroundService.listener = null
            watching = false
            getApplication<Application>().stopService(service)
            if (enable) board.notice = "请允许通知并开启监看渠道，目前仅前台监看"
            return
        }
        WatchForegroundService.listener = { active, reason ->
            watching = active
            if (!active) {
                WatchForegroundService.listener = null
                if (reason != null) board.notice = "$reason，目前仅前台监看"
                if (!visible) stop()
            }
        }
        try {
            getApplication<Application>().startForegroundService(service)
        } catch (_: IllegalStateException) {
            WatchForegroundService.listener?.invoke(false, "系统禁止启动后台监看")
        } catch (_: SecurityException) {
            WatchForegroundService.listener?.invoke(false, "系统权限受限")
        }
    }

    fun background() {
        visible = false
        approvals.sync(null)
        board.suspendTerminals()
        dismiss()
        if (!watching || !notifier.allowed()) stop()
    }

    fun review(session: String, target: String) {
        review = session to target
        if (::board.isInitialized && board.online) locate()
    }

    private fun locate() {
        val (session, target) = review ?: return
        review = null
        dismiss()
        board.release()
        if (session == board.snapshot?.sessionId && target in board.workspace) {
            board.open(target)
            board.history(board.activePane, null)
        } else board.notice = "目标已失效，请刷新看板"
    }

    private fun sync(data: SnapshotV1, baseline: Boolean) {
        if (watching && !notifier.allowed()) {
            board.notice = "通知已关闭，目前仅前台监看"
            watch(false)
            if (!visible) { stop(); return }
        }
        val now = SystemClock.elapsedRealtime()
        val notices = policy.update(data.sessionId, data.agents, now, LocalTime.now().hour,
            baseline, urgentOnly, if (quiet) 22 else 0, if (quiet) 8 else 0, foreground = visible || !watching)
        for (n in notices) notifier.post(data.sessionId, n)
        timer?.cancel()
        policy.due?.let { due ->
            timer = viewModelScope.launch {
                delay(due - now)
                policy.flush(SystemClock.elapsedRealtime())?.let {
                    if (!visible && watching) notifier.post(data.sessionId, it)
                }
            }
        }
        locate()
    }

    override fun onCleared() = stop()

    private var runner: Job? = null
    private var socket: BridgeWsClient.Connection? = null
    private lateinit var rest: BridgeRestClient
    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private val changes = Mutex()
    lateinit var board: WorkbenchController
        private set
    var working by mutableStateOf(false)
        private set
    var detail by mutableStateOf<AgentV1?>(null)
        private set
    var context by mutableStateOf<ReadAgent?>(null)
        private set
    var result by mutableStateOf<String?>(null)
        private set
    private var submitted by mutableStateOf(emptySet<AgentV1>())
    lateinit var explorer: ExplorerController
        private set
    private lateinit var approvals: InlineApprovalController
    val inlineApproval get() = approvals.state?.takeUnless { it.agent in submitted }

    var bound by mutableStateOf<Credentials?>(null)
        private set
    fun bind(credentials: Credentials) {
        if (bound === credentials) return
        stop()
        if (bound != null) {
            board.stageChanged = {}
            review = null
        }
        rest = BridgeRestClient(credentials)
        board = WorkbenchController(credentials.device.scopes, ::dispatch,
            prefs.getInt("outerSp", 12), prefs.getInt("innerSp", 14)) { inner, value ->
            prefs.edit().putInt(if (inner) "innerSp" else "outerSp", value).apply()
        }
        board.macros = prefs.getStringSet("commands", null)?.sorted() ?: board.macros
        board.leftSidebarWidthDp = prefs.getInt("leftWidth", 236)
        board.rightSidebarWidthDp = prefs.getInt("rightWidth", 288)
        board.keyBarExpanded = prefs.getBoolean("keyBar", false)
        board.saveLayout = { left, right, keys ->
            prefs.edit().putInt("leftWidth", left).putInt("rightWidth", right).putBoolean("keyBar", keys).apply()
        }
        fun unauthorized() { socket?.let { fail(it, HttpFailure(401, null)) } }
        explorer = ExplorerController(board, rest, viewModelScope, ::unauthorized)
        approvals = InlineApprovalController(viewModelScope, ::unauthorized) { rest.read(it, ReadAgentRequest(40)) }
        board.stageChanged = {
            explorer.sync()
            approvals.sync(board.activeAgent.takeIf { board.online && visible })
        }
        submitted = emptySet()
        bound = credentials
    }
    fun macros(values: List<String>) {
        board.macros = values.distinct()
        prefs.edit().putStringSet("commands", board.macros.toSet()).apply()
    }
    fun stop() {
        watch(false)
        timer?.cancel()
        policy.clear().forEach { notifier.post("", it) }
        if (::board.isInitialized) {
            board.release()
            board.invalidate(ConnectionState.OFFLINE)
        }
        dismiss()
        socket = null
        runner?.cancel()
        runner = null
    }
    fun refresh() { refreshes.trySend(Unit) }

    private fun fail(ws: BridgeWsClient.Connection, e: Exception? = null) {
        if (socket !== ws) return
        policy.discardDone()
        val revoked = e is HttpFailure && e.status == 401
        board.invalidate(if (revoked) ConnectionState.AUTH_REVOKED else ConnectionState.RECONNECTING)
        dismiss()
        socket = null
        ws.end.complete(if (revoked) State.PairAgain else State.Offline)
    }

    fun start(credentials: Credentials, synced: () -> Unit, expired: () -> Unit) {
        visible = true
        board.resumeTerminals()
        if (watching && !notifier.allowed()) watch(true)
        if (runner?.isActive == true) return
        runner = viewModelScope.launch {
            var diagnostic: String? = null
            fun diagnose(error: Throwable) {
                diagnostic = ConnectionDiagnostics.classifyError(credentials.origin, credentials.tlsMode,
                    ConnectionDiagnostics.hasActiveVpn(getApplication()), error)
                board.notice = diagnostic
            }
            BridgeWsClient(credentials).run({ state ->
                when (state) {
                    State.Connecting -> board.invalidate(if (board.snapshot == null) ConnectionState.CONNECTING else ConnectionState.RECONNECTING)
                    State.Online -> Unit
                    State.Offline -> board.invalidate(ConnectionState.RECONNECTING)
                    State.PairAgain -> { board.invalidate(ConnectionState.AUTH_REVOKED); expired() }
                    else -> {
                        board.invalidate(ConnectionState.OFFLINE)
                        board.notice = when (state) {
                            State.TlsError -> board.notice ?: "证书验证失败"
                            State.ProtocolError -> "协议不兼容"
                            else -> "无访问权限"
                        }
                    }
                }
            }, ::diagnose) { hello ->
                val ws = this
                socket = ws
                end.invokeOnCompletion { viewModelScope.launch { fail(ws) } }
                onEvent = { msg ->
                    viewModelScope.launch {
                        if (socket === ws) {
                            when (board.event(msg)) {
                                EventAction.RECONNECT -> fail(ws)
                                EventAction.REFRESH -> refresh()
                                EventAction.IGNORE -> Unit
                            }
                        }
                    }
                }
                try {
                    val initial = rest.snapshot()
                    if (socket !== ws) return@run
                    val sub = board.baseline(hello, initial.snapshot, initial.etag)
                    check(send(sub) is Ack)
                    if (socket !== ws) return@run
                    board.restore()
                    if (board.notice == diagnostic) board.notice = null
                    synced()
                    sync(initial.snapshot, true)
                    for (tick in refreshes) {
                        delay(180)
                        refreshes.tryReceive()
                        val data = rest.snapshot()
                        if (socket !== ws) return@run
                        check(data.snapshot.sessionId == hello.sessionId && data.snapshot.cursor.epoch == sub.after.epoch)
                        board.merge(data.snapshot, data.etag)
                        sync(data.snapshot, false)
                        submitted = submitted.intersect(data.snapshot.agents.toSet())
                    }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    if (socket === ws) diagnose(e)
                    fail(ws, e)
                }
            }
            watch(false)
        }
    }

    private fun dispatch(request: WsRequestV1) {
        val ws = socket ?: return
        if (request is Subscribe) ws.listen(request.sid) { push ->
            viewModelScope.launch {
                if (socket === ws) {
                    board.push(push)
                    if (push is StreamClosed) { ws.forget(push.sid); refresh() }
                    if (push is Reset && push.reason == "overload") fail(ws)
                    if (push is Opened || push is Reset) {
                        delay(5000)
                        if (socket === ws && PaneSlot.entries.any {
                            val p = board.pane(it)
                            p.sid == push.sid && p.streamId == push.streamId && p.stale
                        }) fail(ws)
                    }
                }
            }
        }
        if (request is Unsubscribe) ws.forget(request.sid)
        viewModelScope.launch {
            try {
                suspend fun transmit() {
                    if (socket !== ws) return
                    if (request is Acquire && (board.active.sid != request.sid ||
                            board.active.controlState != ControlState.REQUESTING)) return
                    val response = ws.send(request)
                    if (socket !== ws) return
                    if (response is WsError && (request is Release || request is Unsubscribe) &&
                        response.code !in listOf(ErrorCode.STALE_WRITE, ErrorCode.NOT_FOUND)) fail(ws)
                    else {
                        board.reply(request, response)
                        if (request is Release && response is WsError && board.active.sid == request.sid &&
                            board.active.stale) fail(ws)
                    }
                }
                if (request is Subscribe || request is Acquire || request is Release || request is Unsubscribe)
                    changes.withLock { transmit() }
                else transmit()
            } catch (e: Exception) { fail(ws, e) }
        }
    }

    fun dismiss() { detail = null; context = null; result = null }
    fun inspect(agent: AgentV1) {
        board.release()
        dismiss()
        detail = agent
        if (agent in submitted) result = "已提交，请核实状态变化"
        val ws = socket ?: return
        if (agent.status != Status.blocked) return
        viewModelScope.launch {
            try {
                val read = rest.read(agent.terminalId, ReadAgentRequest(40))
                if (socket === ws && detail === agent) context = read
            } catch (e: Exception) {
                if (e is HttpFailure && e.status == 401) fail(ws, e)
                if (detail === agent) result = "无法读取问题，请打开终端"
            }
        }
    }

    fun history(slot: PaneSlot) {
        val p = board.pane(slot)
        val ws = socket ?: return
        val id = p.terminalId ?: return
        board.history(slot, "正在读取…")
        viewModelScope.launch {
            val text = try { rest.read(id, ReadAgentRequest(500)).text }
            catch (e: Exception) {
                if (e is HttpFailure && e.status == 401) fail(ws, e)
                "无法读取历史"
            }
            if (socket === ws && board.pane(slot).sid == p.sid && board.pane(slot).viewingHistory)
                board.history(slot, text)
        }
    }

    private fun operation(agent: AgentV1? = null, block: suspend (String) -> String?) {
        val ws = socket ?: return
        if (!board.online || working || (if (agent == null) !board.canManage else !board.canWrite)) return
        val tag = board.etag
        working = true
        viewModelScope.launch {
            try {
                val message = try { block(tag) }
                catch (e: HttpFailure) {
                    when (e.status) {
                        401 -> { fail(ws, e); null }
                        409 -> {
                            if (socket === ws && agent != null) submitted = submitted - agent
                            "目标或状态已变化，已请求刷新，请重新核实"
                        }
                        403 -> "没有权限或程序不在允许列表"
                        else -> "请求失败 · ${e.status}，请手工核实，未重发"
                    }
                } catch (_: IllegalArgumentException) { "参数不合法，请检查名称或输入长度" }
                catch (_: Exception) { "结果未知，请手工核实，未重发" }
                if (socket === ws && message != null) {
                    board.notice = message
                    if (agent != null && detail === agent) result = message
                    refresh()
                }
            } finally { working = false }
        }
    }
    fun submit(agent: AgentV1, action: Approval? = null, text: String = "") {
        sendAgent(agent, context, action, text) { detail === agent && result == null }
    }
    fun submitInline(state: InlineApprovalState, action: Approval) {
        if (action !in state.actions) return
        sendAgent(state.agent, state.context, action, "") {
            inlineApproval === state && board.activeAgent == state.agent
        }
    }
    fun sendChat(text: String) {
        val agent = board.activeAgent ?: return
        if (text.isBlank() || text.toByteArray().size > 16384 || agent.status == Status.blocked) return
        sendAgent(agent, null, null, text) {
            board.activeAgent == agent && board.composerMode == ComposerMode.AGENT_CHAT
        }
    }
    private fun sendAgent(agent: AgentV1, read: ReadAgent?, action: Approval?, text: String, valid: () -> Boolean) {
        val connection = socket
        fun allowed() = valid() && agent !in submitted && board.active.leaseId == null &&
            board.active.controlState != ControlState.REQUESTING
        if (!allowed()) return
        operation(agent) { tag ->
            val id = agent.terminalId
            val latest = if (action != null) rest.read(id, ReadAgentRequest(40)) else null
            if (socket !== connection) return@operation null
            val current = rest.agent(id)
            val keys = if (action != null && read != null && latest != null)
                ApprovalParser.request(agent, read, current, latest, action) else null
            if (socket !== connection || !board.online || !allowed() || board.etag != tag || agent != current ||
                agent !in board.snapshot!!.agents ||
                (if (action == null) agent.status == Status.blocked || text.isBlank()
                else keys == null))
                return@operation "目标或问题已变化，已拦截并请求刷新"
            submitted = submitted.filterNot { it.terminalId == id }.toSet() + agent
            val accepted = if (keys == null) {
                rest.send(id, SendAgentRequest(text), tag).inputStatus == InputStatus.accepted
            } else {
                val receipt = rest.sendKeys(id, keys, tag)
                receipt.inputStatus == InputStatus.accepted && receipt.recordsAccepted == keys.keys.size &&
                    receipt.cleanupStatus != CleanupStatus.unconfirmed
            }
            if (accepted) "已送达，等待状态变化" else "接收不完整，请手工核实，未重发"
        }
    }
    fun preview(kind: CollectionKind, id: String) {
        val connection = socket
        operation { tag ->
            val preview = rest.closePreview(kind, id, tag)
            if (connection === socket && board.online && board.etag == tag) {
                board.dialog = ClosePreviewConfirm(kind, id, preview)
                null
            } else "预览已过期，请重新操作"
        }
    }
    fun close(d: ClosePreviewConfirm) = operation { tag ->
        if (board.snapshot?.revision != d.preview.revision) return@operation "预览已过期，请重新确认"
        val closed = rest.close(d.kind, d.id, CloseRequest(d.preview.confirmId), tag)
        if (closed.state == CloseState.closed) "已关闭" else "关闭待核实 · ${closed.state}"
    }
    fun create(d: NewResourceDialog, value: String, direction: Direction) = operation { tag ->
        when {
            d.agent -> {
                val started = rest.start(StartAgentRequest(value, d.parent!!), tag)
                return@operation "启动请求已送达 · ${started.confirmation}"
            }
            d.kind == CollectionKind.tabs -> rest.createTab(CreateTabRequest(d.parent!!, value), tag)
            d.kind == CollectionKind.panels -> rest.createPanel(CreatePanelRequest(d.parent!!, direction), tag)
            else -> rest.createWorkspace(CreateWorkspaceRequest(value), tag)
        }
        "创建成功"
    }
}
