package com.orchbee.mobile

import com.orchbee.mobile.net.*
import com.orchbee.mobile.protocol.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class NodeBridgeTest {
    @Test(timeout = 25000) fun pinnedRestAndWebSocket() {
        val dir = Files.createTempDirectory("orchbee-pin").toFile()
        try {
            val process = ProcessBuilder("node", "../../../scripts/test-android-bridge.mjs", dir.path)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start()
            try {
                val qr = Json.decodeFromString<PairingQrV1>(process.inputStream.bufferedReader().readLine())
                val rest = BridgeRestClient(qr.origin, qr.spkiSha256)
                assertThrows(javax.net.ssl.SSLException::class.java) {
                    runBlocking { BridgeRestClient(qr.origin, "A".repeat(43) + "=").health() }
                }
                runBlocking {
                    assertTrue(rest.health().ready)
                    val device = rest.pair(PairRequest(qr.code, "Android JVM"))
                    val client = BridgeWsClient(Credentials(qr.origin, qr.spkiSha256, device))
                    var received = false
                    withTimeout(7000) {
                        client.run({}) { hello ->
                            assertEquals(4, hello.maxStreams)
                            assertEquals(Ack("r"), send(UnsubscribeEvents("r")))
                            received = true
                            end.complete(BridgeWsClient.State.PairAgain)
                        }
                    }
                    assertTrue(received)
                }
            } finally {
                process.outputStream.close()
                if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
                assertEquals(0, process.exitValue())
            }
        } finally { dir.deleteRecursively() }
    }
}
