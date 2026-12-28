package com.orchbee.mobile.net

import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import okhttp3.*
import okio.ByteString
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlin.random.Random

class BridgeWsClient(credentials: Credentials) {
    private val http = PinnedTlsFactory.create(credentials.origin, credentials.spkiSha256, credentials.tlsMode)
    private val request = Request.Builder().url(credentials.origin + "/v1/ws")
        .header("Authorization", "Bearer " + credentials.device.token)
        .header("Sec-WebSocket-Protocol", "orchbee.v1").build()

    enum class State { Connecting, Online, Offline, PairAgain, TlsError, ProtocolError, Forbidden }

    // One instance per connection. Never replay a pending write on a new socket.
    class Connection internal constructor() : WebSocketListener() {
        internal val hello = CompletableDeferred<Hello>()
        internal val end = CompletableDeferred<State>()
        private val pending = ConcurrentHashMap<String, CompletableDeferred<Reply>>()
        private val listeners = ConcurrentHashMap<String, (TerminalPush) -> Unit>()
        @Volatile var onEvent: (WsPushV1) -> Unit = {}
        private lateinit var socket: WebSocket
        @Volatile internal var failure: Throwable? = null

        fun listen(sid: String, callback: (TerminalPush) -> Unit) { listeners[sid] = callback }
        fun forget(sid: String) { listeners.remove(sid) }

        suspend fun send(message: WsRequestV1): Reply {
            val json = Json.encodeToString(message)
            require(json.toByteArray().size <= 131072)
            val reply = CompletableDeferred<Reply>()
            require(pending.putIfAbsent(message.rid, reply) == null)
            try {
                if (end.isCompleted || !socket.send(json)) throw IOException("Disconnected")
                return withTimeoutOrNull(40000) { reply.await() } ?: throw IOException("Delivery unknown")
            } finally {
                pending.remove(message.rid)
            }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            socket = webSocket
            if (response.header("Sec-WebSocket-Protocol") != "orchbee.v1" ||
                response.header("Sec-WebSocket-Extensions") != null) end.complete(State.ProtocolError)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) { end.complete(State.ProtocolError) }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (end.isCompleted) return
            try {
                require(text.toByteArray().size <= 8388608)
                val push = Json.decodeFromString<WsPushV1>(text)
                if (!hello.isCompleted) {
                    require(push is Hello)
                    hello.complete(push)
                    return
                }
                when (push) {
                    is Hello -> end.complete(State.ProtocolError)
                    is Reply -> pending[push.rid]?.complete(push)
                    is TerminalPush -> listeners[push.sid]?.invoke(push)
                    else -> onEvent(push)
                }
            } catch (_: Exception) {
                end.complete(State.ProtocolError)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            end.complete(when (code) {
                1008 -> State.PairAgain
                1002, 1009 -> State.ProtocolError
                else -> State.Offline
            })
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failure = response?.let { HttpFailure(it.code, null) } ?: t
            end.complete(when {
                response?.code == 401 -> State.PairAgain
                response?.code == 403 -> State.Forbidden
                response?.code == 426 -> State.ProtocolError
                t is SSLException -> State.TlsError
                else -> State.Offline
            })
        }

        internal fun dispose() {
            end.complete(State.Offline)
            pending.values.forEach { it.completeExceptionally(IOException("Delivery unknown")) }
            listeners.clear()
        }
    }

    suspend fun run(onState: (State) -> Unit, onError: (Throwable) -> Unit = {}, onReady: suspend Connection.(Hello) -> Unit) {
        var wait = 1000L
        while (currentCoroutineContext().isActive) {
            onState(State.Connecting)
            val connection = Connection()
            val socket = http.newWebSocket(request, connection)
            val state = try {
                coroutineScope {
                    val session = launch {
                        val hello = withTimeoutOrNull(5000) { connection.hello.await() }
                        if (hello == null) {
                            connection.end.complete(State.Offline)
                            return@launch
                        }
                        wait = 1000L
                        onState(State.Online)
                        connection.onReady(hello)
                    }
                    connection.end.await().also { session.cancel() }
                }
            } finally {
                connection.dispose()
                // On local stop, let queued lease releases precede the close frame.
                if (currentCoroutineContext().isActive || !socket.close(1000, null)) socket.cancel()
            }
            connection.failure?.let(onError)
            onState(state)
            if (state != State.Offline) return
            delay((wait + Random.nextLong(-150, 151)).coerceAtMost(30000))
            wait = (wait * 2).coerceAtMost(30000)
        }
    }
}
