package com.orchbee.mobile

import com.orchbee.mobile.net.*
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import okhttp3.*
import com.orchbee.mobile.net.Credentials
import okhttp3.mockwebserver.*
import okhttp3.tls.*
import org.junit.*
import org.junit.Assert.*
import java.util.UUID
import javax.net.ssl.SSLException

class NetworkTest {
    private val server = MockWebServer()
    private val leaf = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
    private val pin = CertificatePinner.pin(leaf.certificate).substringAfter("/")
    private val origin get() = server.url("/").toString().dropLast(1)
    private val device = PairedDevice("device", "A".repeat(43), listOf(DeviceScope.read), "2030-01-01T00:00:00Z")

    @Before fun start() {
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(leaf).build().sslSocketFactory(), false)
        server.start()
    }
    @After fun stop() = server.shutdown()

    @Test fun selfSigned() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"requestId":"1","data":{"v":1,"ready":true}}"""))
        assertTrue(BridgeRestClient(origin, pin).health().ready)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun caRejectsUntrustedLeaf() {
        assertThrows(SSLException::class.java) {
            runBlocking { BridgeRestClient(origin, null, tlsMode = TlsMode.ca).health() }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun caWebSocketRejectsUntrustedLeaf() = runBlocking {
        val states = mutableListOf<BridgeWsClient.State>()
        withTimeout(5000) {
            BridgeWsClient(Credentials(origin, null, device, TlsMode.ca)).run({ states.add(it) }) {
                fail("Unexpected hello")
            }
        }
        assertEquals(BridgeWsClient.State.TlsError, states.last())
        assertEquals(0, server.requestCount)
    }

    @Test fun tlsModesNeverDowngradeOrRedirect() {
        for (mode in TlsMode.entries) {
            val hash = pin.takeIf { mode == TlsMode.spki }
            val client = PinnedTlsFactory.create(origin, hash, mode)
            assertFalse(client.followRedirects || client.followSslRedirects)
            assertThrows(IllegalArgumentException::class.java) {
                PinnedTlsFactory.create(origin.replace("https:", "http:"), hash, mode)
            }
            assertThrows(IllegalArgumentException::class.java) {
                PinnedTlsFactory.create(origin, if (hash == null) pin else null, mode)
            }
        }
    }

    @Test fun wrongPin() {
        assertThrows(SSLException::class.java) {
            runBlocking { BridgeRestClient(origin, "A".repeat(43) + "=").health() }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun wrongSan() {
        assertThrows(SSLException::class.java) {
            runBlocking { BridgeRestClient(origin.replace("localhost", "127.0.0.1"), pin).health() }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun writesUseSnapshot() = runBlocking {
        server.enqueue(MockResponse().setHeader("ETag", "\"36\"")
            .setBody("""{"requestId":"1","data":${fixture("snapshot")}}"""))
        server.enqueue(MockResponse().setBody("""{"requestId":"2","data":{"workspaceId":"w"}}"""))
        val client = BridgeRestClient(origin, pin, device)
        assertEquals("\"36\"", client.snapshot().etag)
        client.createWorkspace(CreateWorkspaceRequest("test"))
        server.takeRequest()
        val write = server.takeRequest()
        assertEquals("Bearer " + device.token, write.getHeader("Authorization"))
        UUID.fromString(write.getHeader("Idempotency-Key"))
        assertEquals("\"36\"", write.getHeader("If-Match"))
    }

    @Test fun websocket() = runBlocking {
        server.enqueue(MockResponse().setHeader("Sec-WebSocket-Protocol", "orchbee.v1")
            .withWebSocketUpgrade(object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send("""{"type":"hello","v":1,"connectionId":"c","sessionId":"s","heartbeatMs":15000,"maxStreams":4}""")
                }
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.send("""{"type":"ack","rid":"r"}""")
                }
            }))
        val states = mutableListOf<BridgeWsClient.State>()
        withTimeout(7000) {
            BridgeWsClient(Credentials(origin, pin, device)).run({ states.add(it) }) {
                assertEquals(Ack("r"), send(UnsubscribeEvents("r")))
                end.complete(BridgeWsClient.State.PairAgain)
            }
        }
        val upgrade = server.takeRequest()
        assertEquals("orchbee.v1", upgrade.getHeader("Sec-WebSocket-Protocol"))
        assertNull(upgrade.getHeader("Origin"))
        assertNull(upgrade.getHeader("Sec-WebSocket-Extensions"))
        assertEquals("Bearer " + device.token, upgrade.getHeader("Authorization"))
        assertEquals(BridgeWsClient.State.PairAgain, states.last())
    }

    @Test fun neverReplayPairing() {
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setResponseCode(400))
        val failure = assertThrows(HttpFailure::class.java) {
            runBlocking { BridgeRestClient(origin, pin).pair(PairRequest("AAECAwQFBgcICQoLDA0ODw", "test")) }
        }
        assertEquals(503, failure.status)
        assertEquals(1, server.requestCount)
    }

    @Test fun refusesRedirects() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "$origin/elsewhere"))
        server.enqueue(MockResponse().setResponseCode(401))
        val failure = assertThrows(HttpFailure::class.java) {
            runBlocking { BridgeRestClient(origin, pin, device).agents() }
        }
        assertEquals(302, failure.status)
        assertEquals(1, server.requestCount)
    }

    private fun upgrade(open: (WebSocket) -> Unit) = MockResponse()
        .setHeader("Sec-WebSocket-Protocol", "orchbee.v1")
        .withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = open(webSocket)
        })

    private fun assertStopped(response: MockResponse, expected: BridgeWsClient.State) = runBlocking {
        server.enqueue(response)
        val states = mutableListOf<BridgeWsClient.State>()
        withTimeout(3000) {
            BridgeWsClient(Credentials(origin, pin, device)).run({ states.add(it) }) { fail("Unexpected hello") }
        }
        assertEquals(expected, states.last())
        assertEquals(1, server.requestCount)
    }

    @Test fun unauthorized() = assertStopped(MockResponse().setResponseCode(401), BridgeWsClient.State.PairAgain)
    @Test fun policyClose() = assertStopped(upgrade { it.close(1008, null) }, BridgeWsClient.State.PairAgain)
    @Test fun firstMessageMustBeHello() = assertStopped(upgrade {
        it.send("""{"type":"ack","rid":"r"}""")
    }, BridgeWsClient.State.ProtocolError)

    @Test fun helloTimeoutReconnects() = runBlocking {
        server.enqueue(upgrade {})
        server.enqueue(MockResponse().setResponseCode(401))
        val states = mutableListOf<BridgeWsClient.State>()
        withTimeout(9000) {
            BridgeWsClient(Credentials(origin, pin, device)).run({ states.add(it) }) { fail("Unexpected hello") }
        }
        assertEquals(listOf(BridgeWsClient.State.Connecting, BridgeWsClient.State.Offline,
            BridgeWsClient.State.Connecting, BridgeWsClient.State.PairAgain), states)
    }
}
