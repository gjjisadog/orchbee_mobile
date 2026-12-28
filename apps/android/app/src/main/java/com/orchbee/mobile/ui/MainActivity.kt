package com.orchbee.mobile.ui

import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.orchbee.mobile.net.*
import com.orchbee.mobile.net.BridgeWsClient.State
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.terminal.TerminalWebView
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.time.Instant
import java.util.UUID
import javax.net.ssl.SSLException

class MainActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val credentials = model.credentials
                    when {
                        model.loading -> Text("正在读取配对信息…")
                        credentials == null -> PairingScreen(model.busy, model.notice, model::pair)
                        else -> ConnectedHomeShell(credentials, model)
                    }
                }
            }
        }
    }
}

class HomeModel(app: Application) : AndroidViewModel(app) {
    private val store: CredentialStore = SecureCredentialStore(app)
    var loading by mutableStateOf(true)
    var busy by mutableStateOf(false)
    var credentials by mutableStateOf<Credentials?>(null)
    var notice by mutableStateOf<String?>(null)
    var connected by mutableStateOf(true)

    init {
        viewModelScope.launch {
            try {
                credentials = withContext(Dispatchers.IO) { store.load() }
                if (credentials?.device?.expiresAt?.let { Instant.parse(it) <= Instant.now() } == true) expired()
            } catch (_: Exception) {
                notice = "无法读取本机凭据，请重新配对。"
            } finally { loading = false }
        }
    }

    fun pair(origin: String, pin: String, request: PairRequest) {
        if (busy) return
        busy = true
        notice = null
        viewModelScope.launch {
            try {
                val device = BridgeRestClient(origin, pin).pair(request)
                val paired = Credentials(origin, pin, device)
                check(Instant.parse(device.expiresAt) > Instant.now())
                withContext(Dispatchers.IO) { store.save(paired) }
                connected = true
                credentials = paired
            } catch (_: SSLException) {
                notice = "证书、主机名或指纹不匹配，请在 Mac 上核实。"
            } catch (_: Exception) {
                notice = "配对或保存失败，请检查私网和配对码，并在 Mac 核对设备列表。"
            } finally { busy = false }
        }
    }

    fun expired(reason: String = "设备已失效，请重新配对。") {
        credentials = null
        notice = reason
        busy = true
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { store.clear() } }
                .onFailure { notice = "无法清除失效凭据，请在 Mac 上核对设备。" }
            busy = false
        }
    }

    fun revoke() {
        val paired = credentials ?: return
        connected = false
        busy = true
        viewModelScope.launch {
            try {
                BridgeRestClient(paired).revoke()
                withContext(Dispatchers.IO) { store.clear() }
                notice = "配对已撤销。"
                credentials = null
            } catch (e: Exception) {
                if (e is HttpFailure && e.status == 401) { expired(); return@launch }
                notice = "未能确认撤销，请在 Mac 核实。"
            }
            busy = false
        }
    }
}

private fun NodeV1.firstTerminal(): String? = when (this) {
    is PanelNode -> terminals.firstOrNull()?.terminalId
    is SplitNode -> children.firstNotNullOfOrNull { it.firstTerminal() }
}

@Composable
fun ConnectedHomeShell(credentials: Credentials, model: HomeModel) {
    val owner = LocalLifecycleOwner.current
    var status by remember { mutableStateOf("未连接") }
    var snapshot by remember { mutableStateOf<SnapshotV1?>(null) }
    var frame by remember { mutableStateOf<Frame?>(null) }
    var fallback by remember { mutableStateOf("当前 WebView 不支持安全终端通道") }
    var confirm by remember { mutableStateOf(false) }
    var forget by remember { mutableStateOf(false) }
    val rest = remember(credentials) { BridgeRestClient(credentials) }
    LaunchedEffect(credentials, model.connected, owner) {
        if (!model.connected) { status = "已断开"; frame = null; return@LaunchedEffect }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                BridgeWsClient(credentials).run({ state ->
                    frame = null
                    status = when (state) {
                        State.Connecting -> "连接中…"
                        State.Online -> "同步中…"
                        State.Offline -> "离线，正在重连…"
                        State.PairAgain -> { model.expired(); "凭据失效" }
                        State.TlsError -> "证书验证失败"
                        State.ProtocolError -> "协议不兼容"
                        State.Forbidden -> "无访问权限"
                    }
                }) { hello ->
                    val data = rest.snapshot().snapshot
                    check(data.sessionId == hello.sessionId)
                    snapshot = data
                    val target = data.agents.firstOrNull()?.terminalId ?: data.workspaces.firstNotNullOfOrNull { w ->
                        w.tabs.firstNotNullOfOrNull { it.root.firstTerminal() }
                    }
                    if (target == null) {
                        status = "已连接 · 暂无终端"
                        return@run
                    }
                    while (currentCoroutineContext().isActive) {
                        val sid = UUID.randomUUID().toString()
                        val updates = Channel<Frame?>(Channel.CONFLATED)
                        var stream: String? = null
                        listen(sid) { push ->
                            if (push is Opened && push.mode == Mode.observe) stream = push.streamId
                            if (push.streamId == stream) when (push) {
                                is Frame -> updates.trySend(push)
                                is Reset -> updates.trySend(null)
                                is StreamClosed -> updates.close()
                                else -> Unit
                            }
                        }
                        if (send(Subscribe(UUID.randomUUID().toString(), sid, target, 120, 40)) !is Ack) {
                            forget(sid)
                            status = "已连接 · 订阅失败"
                            return@run
                        }
                        status = "已连接 · 等待画面"
                        while (true) {
                            val update = if (frame == null) withTimeoutOrNull(5000) { updates.receiveCatching() }
                                else updates.receiveCatching()
                            if (update == null) {
                                send(Unsubscribe(UUID.randomUUID().toString(), sid))
                                break
                            }
                            if (update.isClosed) break
                            frame = update.getOrNull()
                            if (frame == null) status = "等待新画面"
                        }
                        frame = null
                        forget(sid)
                        delay(1000)
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is HttpFailure && e.status == 401) model.expired()
                status = "同步失败，请断开后重新连接"
            } finally { frame = null }
        }
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Orchbee", style = MaterialTheme.typography.headlineMedium)
        Text(credentials.origin)
        Text("$status  ·  只读", color = MaterialTheme.colorScheme.primary)
        model.notice?.let { Text(it) }
        snapshot?.let { Text("${it.workspaces.size} 个工作区   ·   ${it.agents.size} 个 Agent") }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (model.connected) TerminalWebView(frame, Modifier.fillMaxSize(),
                onRendererGone = { status = "渲染器重建中 · 只读" },
                onMessage = { if (it is Rendered) status = "已连接" },
                fallback = {
                    LaunchedEffect(snapshot) {
                        snapshot?.agents?.firstOrNull()?.let {
                            fallback = runCatching { rest.read(it.terminalId).text }.getOrDefault("无法读取终端")
                        }
                    }
                    Text(fallback, Modifier.verticalScroll(rememberScrollState()))
                })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton({ model.connected = !model.connected }, enabled = !model.busy) {
                Text(if (model.connected) "断开" else "重新连接")
            }
            TextButton({ confirm = true }, enabled = !model.busy) { Text("撤销配对") }
        }
        if (!model.connected && !model.busy) {
            TextButton({ forget = true }) { Text("仅清除本机凭据") }
        }
    }
    if (forget) AlertDialog(onDismissRequest = { forget = false },
        title = { Text("仅清除本机凭据？") },
        text = { Text("Mac 上的授权仍然有效，请在 Mac 上另行撤销。") },
        confirmButton = { TextButton({ model.expired("已清除本机凭据，请在 Mac 上撤销旧授权。") }) { Text("清除") } },
        dismissButton = { TextButton({ forget = false }) { Text("取消") } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("撤销此设备的访问权限？") },
        text = { Text("之后需要在 Mac 上重新生成配对码。") },
        confirmButton = { TextButton({ confirm = false; model.revoke() }) { Text("撤销") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
