package com.orchbee.mobile.terminal

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.*
import com.orchbee.mobile.ui.theme.colors
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.*
import com.orchbee.mobile.protocol.*
import kotlinx.serialization.json.*
import kotlin.math.roundToInt

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val ROOT = "$ORIGIN/assets/terminal/"
private const val PAGE = ROOT + "terminal.html"
private val assets = setOf(PAGE, ROOT + "xterm.css", ROOT + "xterm.js", ROOT + "terminal-bridge.js")

private class LocalClient(context: android.content.Context, val loaded: (WebView) -> Unit, val gone: () -> Unit) :
    WebViewClient() {
    private val loader = WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url.toString()
        if (url in assets && request.isForMainFrame == (url == PAGE) && request.method == "GET") {
            loader.shouldInterceptRequest(request.url)?.let { return it }
        }
        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), null)
    }
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
    override fun onPageFinished(view: WebView, url: String) { if (url == PAGE) loaded(view) }
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        gone()
        return true
    }
}

fun secureTerminalAvailable() =
    WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
        WebViewFeature.isFeatureSupported(WebViewFeature.POST_WEB_MESSAGE)

@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
@Composable
fun TerminalWebView(
    frame: Frame?, modifier: Modifier = Modifier, viewId: String = "left", readOnly: Boolean = true, fontSp: Int = 14,
    onMessage: (WebViewToNative) -> Unit = {}, onRendererGone: () -> Unit,
    fallback: @Composable () -> Unit = { Text("当前 WebView 不支持安全终端通道") }
) {
    if (!secureTerminalAvailable()) {
        fallback()
        return
    }
    val receive by rememberUpdatedState(onMessage)
    val crashed by rememberUpdatedState(onRendererGone)
    val style = Style(fontSp, if (colors.dark) Theme.dark else Theme.light)
    val zoom = (LocalDensity.current.fontScale * 100).roundToInt()
    var version by remember { mutableIntStateOf(0) }
    key(version) {
        val session = remember { WebViewBridgeSession(viewId) }
        var ready by remember { mutableStateOf(false) }
        var inFlight by remember { mutableStateOf<Rendered?>(null) }
        var last by remember { mutableStateOf<Frame?>(null) }
        var previous by remember { mutableStateOf<Style?>(null) }
        var locked by remember { mutableStateOf(true) }
        val current by rememberUpdatedState(style)
        val active by rememberUpdatedState(!readOnly)
        fun WebView.post(message: NativeToWebView) {
            WebViewCompat.postWebMessage(this, WebMessageCompat(session.send(message)), Uri.parse(ORIGIN))
        }
        AndroidView(modifier = modifier, factory = { context ->
            WebView.setWebContentsDebuggingEnabled(false)
            WebView(context).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                isFocusable = false
                isFocusableInTouchMode = false
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    allowFileAccessFromFileURLs = false
                    allowUniversalAccessFromFileURLs = false
                    domStorageEnabled = false
                    blockNetworkLoads = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                webViewClient = LocalClient(context, {
                    if (previous == null) {
                        previous = current
                        it.post(Init(120, 40, current.fontSp, current.theme))
                    }
                }, {
                    ready = false
                    crashed()
                    version++
                })
                WebViewCompat.addWebMessageListener(this, "Orchbee", setOf(ORIGIN)) { _, data, origin, main, _ ->
                    if (main && origin.toString() == ORIGIN && data.type == WebMessageCompat.TYPE_STRING) {
                        session.receive(data.data.orEmpty())?.let { msg ->
                            when (msg) {
                                Ready -> ready = true
                                is Rendered -> if (msg == inFlight) inFlight = null else return@let
                                is ViewInput, is ViewScroll -> if (!active || !ready) return@let
                                else -> Unit
                            }
                            receive(msg)
                        }
                    }
                }
                loadUrl(PAGE)
            }
        }, onRelease = { it.destroy() }) { web ->
            web.settings.textZoom = zoom
            if (ready) {
                if (style != previous) { web.post(style); previous = style }
                if (readOnly != locked) { web.post(ViewMode(readOnly)); locked = readOnly }
                if (frame?.streamId != last?.streamId && last != null) {
                    web.post(ViewReset)
                    last = null
                    inFlight = null
                }
                if (frame != null && last !== frame && inFlight == null) {
                    inFlight = Rendered(frame.streamId, frame.screen.sequence)
                    last = frame
                    web.post(ViewScreen(frame.streamId, Json.encodeToJsonElement(frame.screen).jsonObject))
                }
            }
        }
    }
}
