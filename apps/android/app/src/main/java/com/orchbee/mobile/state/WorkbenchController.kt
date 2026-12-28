package com.orchbee.mobile.state

import androidx.compose.runtime.*
import com.orchbee.mobile.input.*
import com.orchbee.mobile.protocol.*
import java.math.BigInteger
import java.util.UUID

enum class ConnectionState { CONNECTING, CONNECTED, RECONNECTING, OFFLINE, AUTH_REVOKED }
enum class EventAction { IGNORE, REFRESH, RECONNECT }
enum class SplitMode {
    SINGLE, HORIZONTAL, VERTICAL;

    fun next(horizontal: Boolean, vertical: Boolean): SplitMode = when {
        this == SINGLE && horizontal -> HORIZONTAL
        this != VERTICAL && vertical -> VERTICAL
        else -> SINGLE
    }
}
enum class PaneSlot { LEFT, RIGHT;
    val other get() = if (this == LEFT) RIGHT else LEFT
}
enum class ControlState(val label: String) {
    READ_ONLY("只读"), REQUESTING("请求中"), CONTROLLING("控制中"), DISCONNECTED("已失联")
}
data class Pane(
    val terminalId: String? = null, val sid: String? = null, val streamId: String? = null,
    val controlState: ControlState = ControlState.DISCONNECTED, val leaseId: String? = null,
    val nextSeq: BigInteger = BigInteger.ONE, val sourceWidth: Int = 0, val sourceHeight: Int = 0,
    val latestFrame: Frame? = null, val historyText: String? = null, val viewingHistory: Boolean = false,
    val stale: Boolean = true, val busyMessage: String? = null, val pendingWriteUnknown: Boolean = false,
    val syncRemoteSize: Boolean = false, val pending: Int = 0, val pendingBytes: Int = 0,
    val controlStream: Boolean = false
) {
    val writable get() = !stale && controlState == ControlState.CONTROLLING && controlStream && leaseId != null
    fun disconnected() = Pane(terminalId, latestFrame = latestFrame, sourceWidth = sourceWidth,
        sourceHeight = sourceHeight, pendingWriteUnknown = pendingWriteUnknown || pending > 0)
}

sealed interface Dialog
data class TakeoverConfirm(val sid: String) : Dialog
data class ClosePreviewConfirm(val kind: CollectionKind, val id: String, val preview: ClosePreview) : Dialog
data class PasteConfirm(val target: String, val lease: String, val text: String) : Dialog
data class MacroConfirm(val target: String, val lease: String, val text: String) : Dialog
data class NewResourceDialog(val kind: CollectionKind? = null, val parent: String? = null, val agent: Boolean = false) : Dialog

fun NodeV1.panels(): List<PanelNode> = when (this) {
    is SplitNode -> children.flatMap { it.panels() }
    is PanelNode -> listOf(this)
}
val statusOrder = listOf(Status.blocked, Status.error, Status.working, Status.done, Status.idle, Status.unknown)
private fun id() = UUID.randomUUID().toString()
private fun WsRequestV1.byteCount() = when (this) {
    is Input -> text.toByteArray().size
    is PressKey -> when (key) {
        Key.up, Key.down, Key.left, Key.right -> 3
        else -> 1
    }
    else -> 0
}

// UI actions and socket callbacks are serialized on the main dispatcher.
class WorkbenchController(val scopes: List<DeviceScope>, val dispatch: (WsRequestV1) -> Unit,
    outerFont: Int = 12, innerFont: Int = 14, private val saveFont: (Boolean, Int) -> Unit = { _, _ -> }
) {
    var connectionState by mutableStateOf(ConnectionState.OFFLINE)
    var lastSyncAt by mutableLongStateOf(0)
    var snapshot by mutableStateOf<SnapshotV1?>(null)
        private set
    var etag = ""
        private set
    var changedAt = emptyMap<String, Long>()
        private set
    var workspace = emptyMap<String, String>()
        private set
    var leftPane by mutableStateOf(Pane())
        private set
    var rightPane by mutableStateOf(Pane())
        private set
    var activePane by mutableStateOf(PaneSlot.LEFT)
        private set
    var draftsByTerminalId by mutableStateOf(emptyMap<String, String>())
        private set
    private var outerSp by mutableIntStateOf(outerFont.coerceIn(10, 24))
    private var innerSp by mutableIntStateOf(innerFont.coerceIn(10, 24))
    var inner by mutableStateOf(false)
    val fontSp get() = if (inner) innerSp else outerSp
    var macros by mutableStateOf(listOf("git status", "clear"))
    var dialog by mutableStateOf<Dialog?>(null)
    var notice by mutableStateOf<String?>(null)
    var terminalVisible by mutableStateOf(false)
        private set
    var splitMode by mutableStateOf(SplitMode.SINGLE)
    var tree by mutableStateOf(false)
    var direct by mutableStateOf(false)
    private val router = HardwareKeyRouter()
    var ctrl by mutableStateOf(false)
        private set
    var alt by mutableStateOf(false)
        private set
    val online get() = connectionState == ConnectionState.CONNECTED
    val canWrite get() = online && DeviceScope.write in scopes
    val canManage get() = online && DeviceScope.manage in scopes
    val active get() = pane(activePane)
    val writable get() = terminalVisible && canWrite && active.writable && !active.viewingHistory
    fun pane(slot: PaneSlot) = if (slot == PaneSlot.LEFT) leftPane else rightPane
    private fun set(slot: PaneSlot, p: Pane) {
        if (slot == PaneSlot.LEFT) leftPane = p else rightPane = p
    }
    fun zoom(delta: Int) {
        val value = (fontSp + delta).coerceIn(10, 24)
        if (inner) innerSp = value else outerSp = value
        saveFont(inner, value)
    }
    fun draft(target: String, value: String) { draftsByTerminalId = draftsByTerminalId + (target to value) }
    fun modifiers(ctrlKey: Boolean? = null) {
        when (ctrlKey) {
            true -> router.toggleCtrl()
            false -> router.toggleAlt()
            null -> router.clear()
        }
        ctrl = router.ctrl
        alt = router.alt
    }
    fun invalidate(state: ConnectionState) {
        modifiers()
        direct = false
        dialog = null
        connectionState = state
        for (slot in PaneSlot.entries) set(slot, pane(slot).disconnected())
    }
    fun baseline(hello: Hello, data: SnapshotV1, tag: String): SubscribeEvents {
        check(data.sessionId == hello.sessionId)
        if (snapshot?.sessionId != null && snapshot?.sessionId != hello.sessionId) {
            leftPane = Pane()
            rightPane = Pane()
            draftsByTerminalId = emptyMap()
            terminalVisible = false
        }
        merge(data, tag)
        return SubscribeEvents(id(), hello.sessionId, data.cursor)
    }
    fun event(message: WsPushV1): EventAction {
        val cursor = snapshot?.cursor
        if (message is EventsGap || message is Event && message.cursor.epoch != cursor?.epoch) {
            invalidate(ConnectionState.RECONNECTING)
            return EventAction.RECONNECT
        }
        return if (message is Event && cursor != null && message.cursor > cursor) EventAction.REFRESH else EventAction.IGNORE
    }
    fun merge(data: SnapshotV1, tag: String) {
        check(tag == "\"${data.revision.value}\"")
        val old = snapshot?.agents?.associateBy { it.terminalId }.orEmpty()
        lastSyncAt = System.currentTimeMillis()
        changedAt = data.agents.associate { a ->
            a.terminalId to (if (old[a.terminalId] == a) changedAt[a.terminalId] ?: lastSyncAt else lastSyncAt)
        }
        workspace = buildMap {
            for (w in data.workspaces) for (t in w.tabs) for (p in t.root.panels())
                for (b in p.terminals) put(b.terminalId, w.label)
        }
        snapshot = data
        etag = tag
        if (online) restore()
    }
    private var suspended = false
    fun suspendTerminals() {
        suspended = true
        for (slot in PaneSlot.entries) detach(slot)
    }
    fun resumeTerminals() {
        suspended = false
        if (online) restore()
    }
    fun restore() {
        connectionState = ConnectionState.CONNECTED
        if (suspended) return
        for (slot in PaneSlot.entries) {
            val p = pane(slot)
            if (p.terminalId == null) continue
            if (p.terminalId !in workspace) {
                if (p.sid != null) detach(slot)
            } else if (p.sid == null) {
                val sid = id()
                set(slot, p.copy(sid = sid))
                dispatch(Subscribe(id(), sid, p.terminalId, 120, 40))
            }
        }
    }
    private fun detach(slot: PaneSlot) {
        val sid = pane(slot).sid ?: return
        release(slot)
        set(slot, pane(slot).disconnected())
        dispatch(Unsubscribe(id(), sid))
    }
    fun select(slot: PaneSlot) {
        if (slot != activePane) {
            release()
            activePane = slot
        }
    }
    fun visibleMode(horizontal: Boolean, vertical: Boolean): SplitMode = when {
        rightPane.terminalId == null -> SplitMode.SINGLE
        splitMode == SplitMode.VERTICAL && vertical -> SplitMode.VERTICAL
        splitMode == SplitMode.HORIZONTAL && horizontal -> SplitMode.HORIZONTAL
        else -> SplitMode.SINGLE
    }
    fun open(target: String, split: Boolean = false, mode: SplitMode = SplitMode.HORIZONTAL) {
        if (target !in workspace) return
        val slot = if (split && active.terminalId != null) activePane.other else activePane
        if (split && active.terminalId != null) splitMode = mode
        if (pane(slot).terminalId != target) {
            if (slot == activePane) modifiers()
            detach(slot)
            set(slot, Pane(target))
        }
        terminalVisible = true
        if (online) restore()
    }
    fun back() {
        release()
        terminalVisible = false
    }
    fun acquire(force: Boolean = false) {
        val p = active
        if (!terminalVisible || !canWrite || p.stale || p.sid == null || p.viewingHistory ||
            p.controlState != ControlState.READ_ONLY || force && DeviceScope.takeover !in scopes) return
        set(activePane, p.copy(controlState = ControlState.REQUESTING, busyMessage = null))
        dispatch(Acquire(id(), p.sid, force))
    }
    fun release(slot: PaneSlot = activePane) {
        if (slot == activePane) {
            modifiers()
            direct = false
            dialog = null
        }
        val p = pane(slot)
        if (p.leaseId != null || p.controlState == ControlState.REQUESTING) {
            set(slot, p.copy(leaseId = null, controlState = ControlState.READ_ONLY, syncRemoteSize = false,
                controlStream = false, stale = true, pendingWriteUnknown = p.pendingWriteUnknown || p.pending > 0, pending = 0, pendingBytes = 0))
            p.sid?.let { dispatch(Release(id(), it)) }
        }
    }
    fun push(m: TerminalPush) {
        val slot = PaneSlot.entries.find { pane(it).sid == m.sid } ?: return
        val p = pane(slot)
        if (m !is Opened && m.streamId != p.streamId) return
        when (m) {
            is Opened -> {
                val control = m.mode == Mode.control
                if (control && p.leaseId == null && p.controlState != ControlState.REQUESTING) return
                set(slot, p.copy(streamId = m.streamId, stale = true, controlStream = control,
                    leaseId = if (control) p.leaseId else null,
                    controlState = if (control) p.controlState else ControlState.READ_ONLY,
                    historyText = null, viewingHistory = false))
            }
            is Frame -> {
                val old = p.latestFrame?.takeIf { it.streamId == m.streamId }?.screen
                if (!p.stale && old != null && (m.screen.generation < old.generation ||
                    m.screen.generation == old.generation && m.screen.sequence < old.sequence)) return
                set(slot, p.copy(latestFrame = m, stale = false,
                    sourceWidth = m.screen.sourceWidth, sourceHeight = m.screen.sourceHeight))
            }
            is History -> if (p.writable) history(slot, String(java.util.Base64.getDecoder().decode(m.screen.bytes), Charsets.UTF_8))
            is Reset -> {
                if (slot == activePane) { modifiers(); direct = false }
                set(slot, p.disconnected().copy(sid = p.sid, streamId = p.streamId, controlState = ControlState.READ_ONLY,
                    pendingWriteUnknown = p.pendingWriteUnknown || p.pending > 0 || m.reason == "unknown"))
                if (p.leaseId != null && m.reason !in listOf("lost", "unknown", "takeover")) dispatch(Release(id(), m.sid))
            }
            is StreamClosed -> {
                if (slot == activePane) { modifiers(); direct = false }
                set(slot, p.disconnected())
                notice = "终端流关闭，正在刷新"
            }
        }
    }
    fun reply(request: WsRequestV1, reply: Reply) {
        val sid = when (request) {
            is Acquire -> request.sid
            is Subscribe -> request.sid
            is Input -> request.sid
            is PressKey -> request.sid
            is Resize -> request.sid
            is Scroll -> request.sid
            else -> return
        }
        val slot = PaneSlot.entries.find { pane(it).sid == sid } ?: return
        val p = pane(slot)
        when (request) {
            is Subscribe -> if (reply is WsError) {
                set(slot, p.disconnected())
                notice = "订阅失败 · ${reply.code}，请刷新"
            }
            is Acquire -> {
                if (slot != activePane || p.controlState != ControlState.REQUESTING || !terminalVisible) {
                    if (reply is Ack && !p.stale) dispatch(Release(id(), sid))
                    return
                }
                if (reply is Ack && reply.sid == sid && reply.lease != null) {
                    set(slot, p.copy(leaseId = reply.lease, controlState = ControlState.CONTROLLING,
                        nextSeq = BigInteger.ONE, pendingWriteUnknown = false))
                } else {
                    val busy = (reply as? WsError)?.code == ErrorCode.BUSY
                    set(slot, p.copy(controlState = ControlState.READ_ONLY,
                        busyMessage = if (busy) "目标 ${p.terminalId} 已被其他控制端占用" else null))
                    if (busy) dialog = TakeoverConfirm(sid) else notice = "控制申请失败"
                }
            }
            else -> {
                val lease = when (request) {
                    is Input -> request.lease
                    is PressKey -> request.lease
                    is Resize -> request.lease
                    is Scroll -> request.lease
                    else -> return
                }
                if (lease != p.leaseId) return
                val bytes = request.byteCount()
                set(slot, p.copy(pending = (p.pending - 1).coerceAtLeast(0),
                    pendingBytes = (p.pendingBytes - bytes).coerceAtLeast(0)))
                if (reply !is Ack || reply.sid != sid || bytes > 0 && reply.acceptedBytes != bytes) {
                    set(slot, pane(slot).copy(pendingWriteUnknown = true))
                    release(slot)
                    notice = "输入未确认，请手工核实，未重发"
                }
            }
        }
    }
    fun history(slot: PaneSlot, text: String?) {
        if (slot == activePane) { modifiers(); direct = false }
        set(slot, pane(slot).copy(historyText = text, viewingHistory = text != null))
    }
    fun sync(enabled: Boolean) {
        set(activePane, active.copy(syncRemoteSize = enabled && writable))
    }
    private fun write(build: (String, String, Uint64Dec) -> WsRequestV1): Boolean {
        val p = active
        if (!writable) return false
        val request = build(p.sid!!, p.leaseId!!, Uint64Dec(p.nextSeq.toString()))
        val bytes = p.pendingBytes + request.byteCount()
        if (p.pending >= 32 || bytes > 65536) {
            notice = "输入队列已满，本次未发送"
            return false
        }
        set(activePane, p.copy(nextSeq = p.nextSeq.inc(), pending = p.pending + 1, pendingBytes = bytes))
        dispatch(request)
        return true
    }
    fun resize(grid: Grid) {
        if (active.syncRemoteSize) write { s, l, n -> Resize(id(), s, l, n, grid.cols, grid.rows) }
    }
    fun scroll(direction: ScrollDirection, lines: Int) {
        write { s, l, n -> Scroll(id(), s, l, n, direction, lines) }
    }
    fun key(stroke: Stroke, physicalCtrl: Boolean = false, physicalAlt: Boolean = false) {
        val result = router.route(stroke, writable, physicalCtrl = physicalCtrl, physicalAlt = physicalAlt) ?: return
        modifiers()
        when (result) {
            is Fixed -> write { s, l, n -> PressKey(id(), s, l, n, result.key) }
            is Characters -> input(result.value)
        }
    }
    fun input(text: String): Boolean {
        if (text.toByteArray().size !in 1..16384) { notice = "请输入 1 至 16384 字节，未发送"; return false }
        return write { s, l, n -> Input(id(), s, l, n, text) }
    }
}
