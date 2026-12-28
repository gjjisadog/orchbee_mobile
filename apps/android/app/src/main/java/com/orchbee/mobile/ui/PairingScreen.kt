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
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.concurrent.Executors

@Composable
fun PairingScreen(busy: Boolean, notice: String?, onPair: (String, String, PairRequest) -> Unit) {
    var json by remember { mutableStateOf("") }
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
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(top = 20.dp)
            .background(colors.surfaceRaised, card).border(1.dp, colors.borderDefault, card).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OrchbeeMark(Modifier.size(36.dp))
                Text("Orchbee", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            }
            Text("Mac mini 远程工作台 · Tailscale 私网加密连接", color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            Text("配对 Mac", style = MaterialTheme.typography.titleMedium)
            Text("请连接私有网络，仅使用受信任的 Mac 上显示的配对信息。", color = colors.textSecondary,
                style = MaterialTheme.typography.bodyMedium)
            Segments(listOf("扫码", "粘贴", "手动填写"), if (manual) 2 else if (scanning) 0 else 1, !busy) {
                error = null
                manual = it == 2
                scanning = false
                if (it == 0) camera.launch(Manifest.permission.CAMERA)
            }
            if (scanning) {
                Scanner {
                    scanning = false
                    if (it == null) error = "相机不可用，请手动填写。" else json = it
                }
            } else if (!manual) {
                Field("二维码 JSON", json, true) { json = it }
                remember(json) { runCatching { Json.decodeFromString<PairingQrV1>(json).origin }.getOrNull() }
                    ?.let {
                        Column(Modifier.fillMaxWidth().background(colors.surfaceCanvas, inset).padding(10.dp)) {
                            Text(it, style = MaterialTheme.typography.bodyMedium)
                            Badge("指纹待验证", colors.blocked)
                        }
                    }
            } else {
                Field("Origin · https://主机:端口", origin) { origin = it }
                Field("SPKI SHA-256 · Base64", pin) { pin = it }
                Field("一次性配对码", code, true) { code = it }
            }
            Field("设备名称", name) { name = it }
            (error ?: notice)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = inset, enabled = !busy && !scanning, onClick = {
                error = null
                try {
                    val qr = if (manual) null else Json.decodeFromString<PairingQrV1>(json)
                    if (qr != null && !Instant.parse(qr.expiresAt).isAfter(Instant.now())) {
                        error = "二维码已过期，请重新生成。"
                        return@Button
                    }
                    val host = qr?.origin ?: origin.trim()
                    val hash = qr?.spkiSha256 ?: pin.trim()
                    validateEndpoint(host, hash)
                    onPair(host, hash, PairRequest(qr?.code ?: code.trim(), name.trim()))
                } catch (_: Exception) {
                    error = "请检查二维码、HTTPS 地址、指纹、配对码和设备名称。"
                }
            }) { Text(if (busy) "正在验证…" else "验证并配对") }
        }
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
