package com.orchbee.mobile.ui

import android.app.Application
import android.os.Bundle
import android.os.Build
import android.content.Intent
import com.orchbee.mobile.notify.*
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.*
import com.orchbee.mobile.net.*
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MainActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()
    private val workbench by viewModels<com.orchbee.mobile.state.WorkbenchViewModel>()
    private fun handleIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "orchbee" && intent.data?.host == "pair") {
            model.addHost(intent.dataString.orEmpty())
            intent.data = null
            return
        }
        if (intent.action != "review") return
        workbench.review(intent.getStringExtra(EXTRA_SESSION_ID) ?: return,
            intent.getStringExtra(EXTRA_TERMINAL_ID) ?: return)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            com.orchbee.mobile.ui.theme.OrchbeeTheme(this) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val host = model.vault.active
                    when {
                        model.loading -> Text("正在读取配对信息…")
                        model.loadFailed -> Text("无法读取主机档案。请解锁设备后重启应用，原记录已保留。")
                        host == null || model.pairing != null -> key(model.pairing) { PairingScreen(model) }
                        else -> key(host.id) {
                            ConnectedHomeShell(remember { host.credentials() }, model, workbench, this)
                        }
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
    var vault by mutableStateOf(HostVault.empty)
        private set
    class PairingInput(val raw: String)
    var pairing by mutableStateOf<PairingInput?>(null)
        private set
    var loadFailed by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var connected by mutableStateOf(true)
    private val writes = Mutex()

    init {
        viewModelScope.launch {
            try {
                vault = withContext(Dispatchers.IO) { store.load() }
                val now = Instant.now()
                val expired = vault.profiles.filter { Instant.parse(it.device.expiresAt) <= now }
                if (expired.isNotEmpty()) {
                    update { current -> expired.fold(current) { acc, host -> acc.remove(host.id) } }
                    notice = "过期的主机授权已移除，请重新配对。"
                }
            } catch (_: Exception) {
                loadFailed = true
            } finally { loading = false }
        }
    }

    private suspend fun update(change: (HostVault) -> HostVault) = writes.withLock {
        val next = change(vault)
        if (next != vault) {
            withContext(Dispatchers.IO) { store.save(next) }
            vault = next
        }
    }

    fun addHost(raw: String = "") {
        if (busy) return
        notice = null
        pairing = PairingInput(raw)
    }
    fun cancelPairing() {
        pairing = null
        notice = null
    }

    private fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        viewModelScope.launch {
            try { action() }
            catch (_: Exception) { notice = "无法保存主机档案，请检查存储空间并在主机端核对授权。" }
            finally { busy = false }
        }
    }

    fun pair(origin: String, mode: TlsMode, pin: String?, label: String?, request: PairRequest) = perform {
        val device = try {
            BridgeRestClient(origin, pin, tlsMode = mode).pair(request)
        } catch (e: Exception) {
            notice = ConnectionDiagnostics.classifyError(origin, mode, ConnectionDiagnostics.hasActiveVpn(getApplication()), e)
                .takeUnless { it == ConnectionDiagnostics.vpnHint }
            return@perform
        }
        check(Instant.parse(device.expiresAt) > Instant.now())
        update { it.add(Credentials(origin, pin, device, mode), label) }
        connected = true
        pairing = null
    }

    fun rename(label: String) = perform { update { it.rename(label) } }

    fun select(id: String) = perform {
        connected = false
        update { it.select(id) }
        connected = true
    }

    fun synced(id: String) {
        viewModelScope.launch {
            try {
                update { current ->
                    current.copy(profiles = current.profiles.map {
                        if (it.id == id) it.copy(lastConnectedAt = System.currentTimeMillis()) else it
                    })
                }
            } catch (_: Exception) { notice = "未能保存上次连接时间。" }
        }
    }

    fun remove(revoke: Boolean, reason: String? = null) = perform {
        val host = vault.active ?: return@perform
        connected = false
        if (revoke) try {
            BridgeRestClient(host.credentials()).revoke()
        } catch (e: Exception) {
            if (e !is HttpFailure || e.status != 401) {
                notice = "未能确认撤销，已保留记录。请在主机端核实。"
                return@perform
            }
        }
        update { it.remove(host.id) }
        notice = reason ?: if (revoke) "主机授权已撤销。" else "已移除本机记录，主机端授权仍然有效。"
        connected = true
    }
}
