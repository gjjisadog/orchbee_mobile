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
import javax.net.ssl.SSLException

class MainActivity : ComponentActivity() {
    private val model by viewModels<HomeModel>()
    private val workbench by viewModels<com.orchbee.mobile.state.WorkbenchViewModel>()
    private fun review(intent: Intent) {
        if (intent.action != "review") return
        workbench.review(intent.getStringExtra(EXTRA_SESSION_ID) ?: return,
            intent.getStringExtra(EXTRA_TERMINAL_ID) ?: return)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        review(intent)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) review(intent)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            com.orchbee.mobile.ui.theme.OrchbeeTheme(this) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val credentials = model.credentials
                    when {
                        model.loading -> Text("正在读取配对信息…")
                        credentials == null -> PairingScreen(model.busy, model.notice, model::pair)
                        else -> ConnectedHomeShell(credentials, model, workbench, this)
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
