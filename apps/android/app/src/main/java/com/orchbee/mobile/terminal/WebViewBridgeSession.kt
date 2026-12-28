package com.orchbee.mobile.terminal

import com.orchbee.mobile.protocol.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private val epochs = AtomicInteger()

class WebViewBridgeSession(
    val viewId: String = UUID.randomUUID().toString(),
    val epoch: Uint64Dec = Uint64Dec(epochs.incrementAndGet().toString())
) {
    private var incoming = Uint64Dec("0")
    private var outgoing = Uint64Dec("0")
    private var ready = false
    private var readOnly = true

    fun receive(raw: String): WebViewToNative? = runCatching {
        require(raw.length <= 524288 && outgoing.value != "0")
        val envelope = Json.decodeFromString<WebViewEnvelopeV1>(raw)
        require(envelope.viewId == viewId && envelope.epoch == epoch && envelope.seq > incoming)
        require(Json.parseToJsonElement(raw) == Json.encodeToJsonElement(envelope))
        val message = envelope.message() as WebViewToNative
        require((message == Ready) != ready)
        if (message is ViewInput || message is ViewScroll) require(!readOnly)
        incoming = envelope.seq
        ready = true
        message
    }.getOrNull()

    fun send(message: NativeToWebView): String {
        require(if (message is Init) outgoing.value == "0" else ready)
        val (type, payload) = when (message) {
            is Init -> "init" to Json.encodeToJsonElement(message)
            is Style -> "style" to Json.encodeToJsonElement(message)
            is ViewMode -> {
                readOnly = message.readOnly
                "mode" to Json.encodeToJsonElement(message)
            }
            is ViewScreen -> "screen" to Json.encodeToJsonElement(message)
            ViewReset -> "reset" to JsonObject(emptyMap())
        }
        outgoing = outgoing.next()
        return Json.encodeToString(WebViewEnvelopeV1(1, viewId, epoch, outgoing, type, payload.jsonObject))
    }
}
