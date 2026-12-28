package com.orchbee.mobile.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import com.orchbee.mobile.ui.theme.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.net.ConnectionDiagnostics
import com.orchbee.mobile.net.validHostLabel
import androidx.activity.compose.BackHandler
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.time.Instant
import java.util.concurrent.Executors

@Composable
fun PairingScreen(home: HomeModel) {
    val busy = home.busy
    val canReturn = home.vault.active != null
    BackHandler(canReturn) { if (!busy) home.cancelPairing() }
    var raw by remember { mutableStateOf(home.pairing?.raw.orEmpty()) }
    val payload = remember(raw) { runCatching { PairingUriParser.parse(raw) }.getOrNull() }
    var mode by remember { mutableStateOf(TlsMode.ca) }
    var label by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(Build.MODEL) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        scanning = it
        error = if (it) null else "未获相机权限，可粘贴二维码内容或手动填写。"
    }
    Box(Modifier.fillMaxSize().background(colors.surfaceSubtle).verticalScroll(rememberScrollState()).padding(16.dp),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(top = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OrchbeeMark(Modifier.size(56.dp), inBadge = true)
            Text("Orchbee", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("远程开发工作台", color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
            val shape = RoundedCornerShape(14.dp)
            Column(Modifier.padding(top = 12.dp).fillMaxWidth()
                .background(colors.surfaceRaised, shape).border(1.dp, colors.borderDefault, shape).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("配对主机", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (canReturn) TextButton(home::cancelPairing, enabled = !busy) { Text("返回") }
                }
                Text("请与可信主机端显示的地址和验证方式核对，确认后再配对。", color = colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium)
                Segments(listOf("扫码", "粘贴", "手动填写"), if (manual) 2 else if (scanning) 0 else 1, !busy) {
                    error = null
                    home.notice = null
                    manual = it == 2
                    scanning = false
                    if (it == 0) camera.launch(Manifest.permission.CAMERA)
                }
                if (scanning) {
                    Scanner {
                        scanning = false
                        if (it == null) error = "相机不可用，请手动填写。" else raw = it
                    }
                } else if (!manual) {
                    Field("配对链接或二维码 JSON", raw, true) { raw = it; error = null; home.notice = null }
                    if (payload != null) {
                        HostPreview(payload)
                        VpnBanner(payload.origin)
                    } else if (raw.isNotEmpty()) Text("配对链接或二维码格式无效。", color = colors.error)
                } else {
                    Segments(listOf("HTTPS CA", "自签 SPKI"), mode.ordinal, !busy) { mode = TlsMode.entries[it] }
                    if (mode == TlsMode.ca) Text("适用于 Tailscale Serve / 反向代理", color = colors.textSecondary)
                    Field("HTTPS 地址", origin) { origin = it }
                    VpnBanner(origin.trim())
                    if (mode == TlsMode.spki) Field("SPKI SHA-256 · Base64", pin) { pin = it }
                    Field("一次性配对码", code, true) { code = it }
                    Field("主机备注名（可选）", label) { label = it }
                }
                Field("设备名称", name) { name = it }
                (error ?: home.notice)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = card,
                    enabled = !busy && !scanning && (manual || payload != null), onClick = {
                    error = null
                    try {
                        val qr = if (manual) null else requireNotNull(payload)
                        if (qr != null && !Instant.parse(qr.expiresAt).isAfter(Instant.now())) {
                            error = "二维码已过期，请重新生成。"
                            return@Button
                        }
                        val host = qr?.origin ?: origin.trim()
                        val tls = qr?.tlsMode ?: mode
                        val hash = if (tls == TlsMode.ca) null else qr?.spkiSha256 ?: pin.trim()
                        val hostLabel = if (manual) label.trim().takeIf { it.isNotEmpty() } else qr?.hostLabel
                        validateEndpoint(host, hash, tls)
                        require(hostLabel.isNullOrBlank() || validHostLabel(hostLabel))
                        home.pair(host, tls, hash, hostLabel, PairRequest(qr?.code ?: code.trim(), name.trim()))
                    } catch (_: Exception) {
                        error = "请检查二维码、HTTPS 地址、指纹、配对码和设备名称。"
                    }
                }) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (busy) "正在验证…" else "验证并配对")
                }
            }
        }
    }
}

@Composable
private fun HostPreview(payload: PairingPayloadV2) {
    val expiry = remember(payload) { Instant.parse(payload.expiresAt) }
    var expired by remember(expiry) { mutableStateOf(!expiry.isAfter(Instant.now())) }
    LaunchedEffect(expiry) {
        delay(expiry.toEpochMilli() - System.currentTimeMillis())
        expired = true
    }
    Column(Modifier.fillMaxWidth().background(colors.surfaceCanvas, card).border(1.dp, colors.borderDefault, card)
        .padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(payload.hostLabel?.takeIf { it.isNotBlank() } ?: payload.origin.toHttpUrl().host, fontWeight = FontWeight.Bold)
        Text(payload.origin, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (payload.tlsMode == TlsMode.ca) Badge("HTTPS CA", colors.ca)
            else Badge("SPKI 指纹锁定", colors.blocked)
            Text(if (expired) "已过期" else "有效至 " +
                expiry.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")),
                color = if (expired) colors.error else colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        payload.spkiSha256?.let {
            Text(it, fontFamily = FontFamily.Monospace, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun VpnBanner(origin: String) {
    if (!ConnectionDiagnostics.isTailscaleHost(origin)) return
    val context = LocalContext.current
    var vpn by remember { mutableStateOf(ConnectionDiagnostics.hasActiveVpn(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            override fun onLost(network: Network) { vpn = false }
        }
        manager?.registerDefaultNetworkCallback(callback)
        onDispose { manager?.unregisterNetworkCallback(callback) }
    }
    if (!vpn) Row(Modifier.fillMaxWidth().clip(card).background(colors.blocked.copy(alpha = .10f))
        .border(1.dp, colors.blocked.copy(alpha = .25f), card).stripe(colors.blocked).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), colors.blocked)
        Text(ConnectionDiagnostics.vpnHint, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Button({
            val intent = context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")
            if (intent == null || runCatching { context.startActivity(intent) }.isFailure)
                android.widget.Toast.makeText(context, "请先安装并登录 Tailscale。", android.widget.Toast.LENGTH_LONG).show()
        }, shape = inset, contentPadding = PaddingValues(8.dp),
            colors = ButtonDefaults.buttonColors(colors.brandAccent, colors.brandOnAccent)) { Text("打开 Tailscale") }
    }
}

@Composable
private fun Field(title: String, value: String, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable
private fun Scanner(done: (String?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val frame = RoundedCornerShape(12.dp)
    AndroidView({ view }, Modifier.fillMaxWidth().height(260.dp).clip(frame).border(1.dp, colors.brandAccent, frame))
    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var provider: ProcessCameraProvider? = null
        var active = true
        future.addListener({
            if (active) try {
                provider = future.get()
                provider!!.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) { done(null) }
        }, main)
        val reader = QRCodeReader()
        analysis.setAnalyzer(worker) { image ->
            try {
                val plane = image.planes[0]
                val data = ByteArray(plane.buffer.remaining())
                plane.buffer.get(data)
                val result = decodeQr(reader, data, plane.rowStride, image.width, image.height)
                main.execute { if (active) done(result) }
            } catch (_: ReaderException) {
                // No complete QR in this frame.
            } finally { image.close() }
        }
        onDispose {
            active = false
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            worker.shutdown()
        }
    }
}

internal fun decodeQr(reader: QRCodeReader, data: ByteArray, stride: Int, width: Int, height: Int): String {
    val y = PlanarYUVLuminanceSource(data, stride, height, 0, 0, width, height, false)
    return reader.decode(BinaryBitmap(HybridBinarizer(y))).text
}
