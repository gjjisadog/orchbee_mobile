package com.orchbee.mobile.protocol

import kotlinx.serialization.*
import kotlinx.serialization.json.*

sealed interface WebMessage
sealed interface NativeToWebView : WebMessage
sealed interface WebViewToNative : WebMessage
@Serializable enum class Theme { light, dark }
@Serializable data class Init(val cols: Int, val rows: Int, val fontSp: Int, val theme: Theme) : NativeToWebView {
    init { grid(cols, rows); require(fontSp in 10..24) }
}
@Serializable data class Style(val fontSp: Int, val theme: Theme) : NativeToWebView {
    init { require(fontSp in 10..24) }
}
@Serializable data class ViewMode(val readOnly: Boolean) : NativeToWebView
@Serializable data class ViewScreen(val streamId: String, val screen: JsonObject) : NativeToWebView {
    init {
        require(streamId.isNotEmpty() && streamId.none(Char::isISOControl))
        when {
            "sourceWidth" in screen -> Json.decodeFromJsonElement<FrameScreenV1>(screen)
            "startRow" in screen -> Json.decodeFromJsonElement<HistoryScreenV1>(screen)
            else -> Json.decodeFromJsonElement<ScreenV1>(screen)
        }
    }
}
@Serializable data object ViewReset : NativeToWebView
@Serializable data object Ready : WebViewToNative
@Serializable data class Rendered(val streamId: String, val sequence: Uint64Dec) : WebViewToNative {
    init { require(streamId.isNotEmpty() && streamId.none(Char::isISOControl)) }
}
@Serializable data class Grid(val cols: Int, val rows: Int) : WebViewToNative {
    init { grid(cols, rows) }
}
@Serializable data class ViewInput(val text: String) : WebViewToNative { init { inputText(text) } }
@Serializable data class ViewScroll(val direction: ScrollDirection, val lines: Int) : WebViewToNative {
    init { require(lines in 1..100) }
}
@Serializable data class Selection(val text: String) : WebViewToNative {
    init { require(text.toByteArray().size <= 65536) }
}

@Serializable data class WebViewEnvelopeV1(
    val v: Int, val viewId: String, val epoch: Uint64Dec, val seq: Uint64Dec,
    val type: String, val payload: JsonObject
) {
    init { require(v == 1 && viewId.isNotEmpty() && viewId.none(Char::isISOControl)) }

    private inline fun <reified T : WebMessage> decode(): T {
        val message = Json.decodeFromJsonElement<T>(payload)
        require(Json.encodeToJsonElement(message) == payload)
        return message
    }

    fun message(): WebMessage = when (type) {
        "init" -> decode<Init>()
        "style" -> decode<Style>()
        "mode" -> decode<ViewMode>()
        "screen" -> decode<ViewScreen>()
        "reset" -> decode<ViewReset>()
        "ready" -> decode<Ready>()
        "rendered" -> decode<Rendered>()
        "grid" -> decode<Grid>()
        "input" -> decode<ViewInput>()
        "scroll" -> decode<ViewScroll>()
        "selection" -> decode<Selection>()
        else -> throw IllegalArgumentException()
    }
}
