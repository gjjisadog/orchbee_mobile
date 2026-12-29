package com.orchbee.mobile

import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.terminal.WebViewBridgeSession
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

fun fixture(name: String) = ContractTest::class.java.getResource("/$name.v1.json")!!.readText()

val explorerFixture = Json.parseToJsonElement(fixture("workspace-explorer")).jsonObject

class ContractTest {
    private inline fun <reified T> explorerSample(name: String): T {
        val sample = explorerFixture.getValue(name)
        val data = Json.decodeFromJsonElement<T>(sample)
        assertEquals(sample, Json.encodeToJsonElement(data))
        return data
    }

    @Test fun workspaceExplorer() {
        val files = explorerSample<FileListResponseV1>("files")
        val file = explorerSample<FileContentResponseV1>("file")
        assertEquals(files.entries.single().path, file.path)
        assertEquals(16L, file.size)
        assertEquals("const port = 2;\n", file.text)
        val match = explorerSample<SearchResponseV1>("search").groups.single().matches.single()
        assertEquals("port", match.preview.substring(match.column - 1, match.endColumn - 1))
        assertEquals(1L, explorerSample<GitStatusResponseV1>("gitStatus").unstaged.single().additions)
        assertTrue(explorerSample<GitDiffResponseV1>("gitDiff").diff.endsWith("+const port = 2;\n"))
    }

    @Test fun explorerBoundsAndNulls() {
        assertEquals(4294967296L, FileEntryV1("x", "x", "file", 4294967296L).size)
        assertNull(FileEntryV1("src", "src", "dir", null).gitStatus)
        for (path in listOf("../x", "/x", "a/./b", "x\u0000", "a//b", "a\\b", ""))
            assertThrows(IllegalArgumentException::class.java) { FileEntryV1("x", path, "file", 1) }
        assertThrows(IllegalArgumentException::class.java) { SearchMatchV1(1, 3, 1, "bad") }
        assertThrows(IllegalArgumentException::class.java) { GitFileChangeV1("x", "E", false) }
    }

    private inline fun <reified T> roundTrip(name: String): T {
        val raw = fixture(name)
        val value = Json.decodeFromString<T>(raw)
        assertEquals(Json.parseToJsonElement(raw), Json.encodeToJsonElement(value))
        return value
    }

    @Test fun snapshot() {
        val snapshot = roundTrip<SnapshotV1>("snapshot")
        assertEquals("9007199254740993", snapshot.cursor.sequence.value)
        assertTrue(snapshot.cursor > snapshot.cursor.copy(sequence = Uint64Dec("9007199254740992")))
        assertThrows(IllegalArgumentException::class.java) { snapshot.cursor.compareTo(snapshot.cursor.copy(epoch = "other")) }
    }

    @Test fun unsigned() {
        assertTrue(Uint64Dec("18446744073709551615") > Uint64Dec("9999999999999999999"))
        for (value in listOf("18446744073709551616", "00", "-1", "1.0", "")) {
            assertThrows(IllegalArgumentException::class.java) { Uint64Dec(value) }
        }
    }

    @Test fun requests() { assertEquals(10, roundTrip<List<WsRequestV1>>("ws-requests").size) }
    @Test fun pushes() { assertEquals(10, roundTrip<List<WsPushV1>>("ws-pushes").size) }
    @Test fun pairing() {
        val qr = roundTrip<PairingQrV1>("pairing-qr")
        for (origin in listOf("http://localhost", "https://user@localhost", "https://localhost/path")) {
            assertThrows(IllegalArgumentException::class.java) { validateEndpoint(origin, qr.spkiSha256) }
        }
    }

    private val pairingV2 = Json.parseToJsonElement(
        javaClass.getResource("/pairing-uri.v2.json")!!.readText()).jsonObject

    @Test fun pairingUriFixtures() {
        for (key in listOf("ca", "spki", "legacy")) {
            val sample = pairingV2.getValue(key).jsonObject
            val raw = (sample["uri"] ?: sample.getValue("json")).jsonPrimitive.content
            val payload = PairingUriParser.parse(raw)
            assertEquals(sample["expected"], Json.encodeToJsonElement(payload))
            if (key == "legacy") assertEquals(payload, PairingUriParser.parse(fixture("pairing-qr")))
        }
    }

    @Test fun maliciousPairingUris() {
        val ca = pairingV2.getValue("ca").jsonObject.getValue("uri").jsonPrimitive.content
        val spki = pairingV2.getValue("spki").jsonObject.getValue("uri").jsonPrimitive.content
        val invalid = listOf("&x=1", "&c=x", "&n=x", "&p=bad", "&p=", "#frag", "&", "\n").map { ca + it } +
            listOf("https" to "http", "https" to "https%00", "bridge" to "user%40bridge",
                "bridge" to "bridge%2Fpath", "t=ca" to "t=spki", "t=ca" to "t=CA", "v=2" to "v=1",
                "v=2" to "v=%zz", "c=AA" to "c=+", "n=" to "n=%0A", "n=" to "n=%FF",
                "n=" to "n=" + "a".repeat(81), "orchbee" to "https").map { (a, b) -> ca.replace(a, b) } +
            listOf("0", "-1", "01", "1.2", "NaN", "253402300800", "").map { ca.replace("1893456120", it) } +
            "votce".map { key -> "orchbee://pair?" + ca.substringAfter('?').split('&')
                .filterNot { it.startsWith("$key=") }.joinToString("&") } +
            listOf(spki.replace("t=spki", "t=ca"), spki.replace("p=AA", "p="),
                spki.replace(Regex("&p=[^&]+"), ""), fixture("pairing-qr").replace("https", "http"))
        for (value in invalid) assertThrows(IllegalArgumentException::class.java) { PairingUriParser.parse(value) }
    }

    @Test fun webMessages() {
        val session = WebViewBridgeSession("left", Uint64Dec("3"))
        for (item in roundTrip<List<WebViewEnvelopeV1>>("webview-bridge")) {
            when (val message = item.message()) {
                is NativeToWebView -> {
                    val sent = Json.decodeFromString<WebViewEnvelopeV1>(session.send(message))
                    assertEquals(item.copy(seq = sent.seq), sent)
                }
                is WebViewToNative -> assertEquals(message, session.receive(Json.encodeToString(item)))
            }
        }
    }

    @Test fun rejectsStaleAndOversizeMessages() {
        val session = WebViewBridgeSession("left", Uint64Dec("3"))
        session.send(Init(80, 24, 14, Theme.dark))
        val ready = """{"v":1,"viewId":"left","epoch":"3","seq":"1","type":"ready","payload":{}}"""
        for (bad in listOf(ready.replace("left","right"), ready.replace("3","2"),
            ready.replace("ready","unknown"), ready.replace("\"1\"","1"))) assertNull(session.receive(bad))
        assertEquals(Ready, session.receive(ready))
        val input = ready.replace("ready","input").replace("{}", """{"text":"字"}""")
        assertNull(session.receive(input))
        val next = input.replace("\"1\"", "\"2\"")
        assertNull(session.receive(next))
        session.send(ViewMode(false))
        assertNull(session.receive(next.replace("字","字".repeat(5462))))
        assertNull(session.receive(next.replace("input","selection").replace("字","字".repeat(21846))))
        assertEquals(ViewInput("字"), session.receive(next))
        assertNull(session.receive(next))
    }

    @Test fun offlineCameraWithPaddedRows() {
        val json = fixture("pairing-qr")
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(json, com.google.zxing.BarcodeFormat.QR_CODE, 512, 512)
        val stride = 528
        val data = ByteArray(stride * 512) { i ->
            if (i % stride < 512 && matrix[i % stride, i / stride]) 0 else -1
        }
        assertEquals(json, com.orchbee.mobile.ui.decodeQr(com.google.zxing.qrcode.QRCodeReader(), data, stride, 512, 512))
    }
}
