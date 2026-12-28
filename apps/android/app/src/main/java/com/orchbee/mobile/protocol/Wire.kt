package com.orchbee.mobile.protocol

import kotlinx.serialization.*
import java.util.Base64

fun grid(cols: Int, rows: Int) = require(cols in 1..4096 && rows in 1..4096 && cols * rows <= 262144)
@Serializable enum class ScrollDirection { up, down }
@Serializable enum class Mode { observe, control }

@Serializable sealed interface WsRequestV1 { val rid: String }

@Serializable @SerialName("events.sub")
data class SubscribeEvents(override val rid: String, val sessionId: String, val after: Cursor) : WsRequestV1
@Serializable @SerialName("events.unsub")
data class UnsubscribeEvents(override val rid: String) : WsRequestV1
@Serializable @SerialName("term.sub")
data class Subscribe(override val rid: String, val sid: String, val terminalId: String, val cols: Int, val rows: Int) : WsRequestV1 {
    init { grid(cols, rows) }
}
@Serializable @SerialName("term.unsub")
data class Unsubscribe(override val rid: String, val sid: String) : WsRequestV1
@Serializable @SerialName("term.release")
data class Release(override val rid: String, val sid: String) : WsRequestV1
@Serializable @SerialName("term.acquire")
data class Acquire(override val rid: String, val sid: String, val takeover: Boolean) : WsRequestV1
@Serializable @SerialName("term.input")
data class Input(override val rid: String, val sid: String, val lease: String, val n: Uint64Dec, val text: String) : WsRequestV1 {
    init { require(n.value != "0"); inputText(text) }
}
@Serializable @SerialName("term.key")
data class PressKey(override val rid: String, val sid: String, val lease: String, val n: Uint64Dec, val key: Key) : WsRequestV1 {
    init { require(n.value != "0") }
}
@Serializable @SerialName("term.resize")
data class Resize(override val rid: String, val sid: String, val lease: String, val n: Uint64Dec, val cols: Int, val rows: Int) : WsRequestV1 {
    init { require(n.value != "0"); grid(cols, rows) }
}
@Serializable @SerialName("term.scroll")
data class Scroll(override val rid: String, val sid: String, val lease: String, val n: Uint64Dec, val direction: ScrollDirection, val lines: Int) : WsRequestV1 {
    init { require(n.value != "0" && lines in 1..100) }
}

private fun screen(encoding: String, full: Boolean, width: Int, height: Int, bytes: String) {
    grid(width, height)
    require(encoding == "ansi" && full && bytes.length <= 8388608 && bytes.length % 4 == 0)
    Base64.getDecoder().decode(bytes)
}

@Serializable data class ScreenV1(
    val encoding: String, val full: Boolean, val sequence: Uint64Dec, val generation: Uint64Dec,
    val revision: Uint64Dec, val width: Int, val height: Int,
    val bytes: String) {
    init {
        screen(encoding, full, width, height, bytes)
    }
}
@Serializable data class FrameScreenV1(
    val encoding: String, val full: Boolean, val sequence: Uint64Dec, val generation: Uint64Dec,
    val revision: Uint64Dec, val width: Int, val height: Int,
    val bytes: String, val sourceWidth: Int, val sourceHeight: Int) {
    init {
        screen(encoding, full, width, height, bytes)
        grid(sourceWidth, sourceHeight)
    }
}
@Serializable data class HistoryScreenV1(
    val encoding: String, val full: Boolean, val sequence: Uint64Dec, val generation: Uint64Dec,
    val revision: Uint64Dec, val width: Int, val height: Int,
    val bytes: String, val startRow: Uint64Dec, val totalRows: Uint64Dec) {
    init {
        screen(encoding, full, width, height, bytes)
    }
}

@Serializable sealed interface WsPushV1
@Serializable sealed interface Reply : WsPushV1 { val rid: String }
@Serializable sealed interface TerminalPush : WsPushV1 {
    val sid: String
    val streamId: String
}
@Serializable @SerialName("hello")
data class Hello(val v: Int, val connectionId: String, val sessionId: String, val heartbeatMs: Int, val maxStreams: Int) : WsPushV1 {
    init { require(v == 1 && heartbeatMs == 15000 && maxStreams == 4 && sessionId.isNotEmpty() && connectionId.isNotEmpty()) }
}
@Serializable @SerialName("ack")
data class Ack(override val rid: String, val sid: String? = null, val lease: String? = null, val acceptedBytes: Int? = null) : Reply
@Serializable @SerialName("error")
data class WsError(override val rid: String, val code: ErrorCode, val delivery: DeliveryState, val acceptedBytes: Int? = null) : Reply
@Serializable @SerialName("event")
data class Event(val cursor: Cursor, val name: String, val workspaceId: String? = null, val panelId: String? = null) : WsPushV1
@Serializable @SerialName("events.gap")
data class EventsGap(val reason: String) : WsPushV1
@Serializable @SerialName("term.opened")
data class Opened(override val sid: String, override val streamId: String, val mode: Mode) : TerminalPush
@Serializable @SerialName("term.frame")
data class Frame(override val sid: String, override val streamId: String, val screen: FrameScreenV1) : TerminalPush
@Serializable @SerialName("term.history")
data class History(override val sid: String, override val streamId: String, val screen: HistoryScreenV1) : TerminalPush
@Serializable @SerialName("term.reset")
data class Reset(override val sid: String, override val streamId: String, val reason: String) : TerminalPush
@Serializable @SerialName("term.closed")
data class StreamClosed(override val sid: String, override val streamId: String, val reason: String) : TerminalPush
