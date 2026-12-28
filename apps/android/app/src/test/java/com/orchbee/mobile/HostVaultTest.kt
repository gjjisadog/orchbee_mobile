package com.orchbee.mobile

import com.orchbee.mobile.net.*
import com.orchbee.mobile.protocol.*
import com.orchbee.mobile.ui.DeviceGuidance
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class HostVaultTest {
    private val device = PairedDevice("a", "A".repeat(43), listOf(DeviceScope.read), "2030-01-01T00:00:00Z")
    private val pinned = Credentials("https://a.example:9000", "A".repeat(43) + "=", device)
    private val ca = Credentials("https://b.example.ts.net", null, device, TlsMode.ca)

    @Test fun migrateExactlyOnce() {
        val legacy = Json.encodeToString(pinned)
        assertFalse(legacy.contains("tlsMode"))
        var written = ""
        val vault = HostVault.decode(legacy) { written = Json.encodeToString(it) }
        val restored = HostVault.decode(written) { fail("Migrated twice") }
        assertEquals(vault.activeId, restored.activeId)
        val host = restored.profiles.single()
        assertEquals("a.example", host.label)
        assertEquals(TlsMode.spki, host.tlsMode)
        assertEquals(legacy, Json.encodeToString(host.credentials()))
        assertThrows(IllegalArgumentException::class.java) {
            HostVault.decode(legacy.replace("https", "http")) { fail("Corrupt data overwritten") }
        }
    }

    @Test fun independentProfiles() {
        val first = HostVault.empty.add(pinned)
        val both = first.add(ca, "主机 B")
        assertEquals("主机 B", both.active!!.label)
        val switched = both.select(first.activeId!!).rename("  主机 A ")
        assertEquals("主机 A", switched.active!!.label)
        assertEquals(pinned.spkiSha256, switched.active!!.credentials().spkiSha256)
        assertThrows(IllegalArgumentException::class.java) { switched.select("missing") }
        assertThrows(IllegalArgumentException::class.java) { switched.rename(" ") }
        val remaining = switched.remove(first.activeId!!)
        assertEquals(both.active, remaining.active)
        assertNull(remaining.active!!.spkiSha256)
        assertEquals(HostVault.empty, remaining.remove(both.activeId!!))
    }

    @Test fun tailscaleRange() {
        for (host in listOf("host.TS.net:9443", "100.64.0.0", "100.127.255.255"))
            assertTrue(ConnectionDiagnostics.isTailscaleHost("https://$host"))
        for (host in listOf("ts.net", "nots.net", "x.ts.net.evil", "100.63.255.255", "100.128.0.0", "100.64.0.256"))
            assertFalse(ConnectionDiagnostics.isTailscaleHost("https://$host"))
    }

    @Test fun actionableConnectionFailures() {
        fun hint(error: Throwable, vpn: Boolean = true, mode: TlsMode = TlsMode.ca) =
            ConnectionDiagnostics.classifyError(ca.origin, mode, vpn, error)
        assertTrue(hint(UnknownHostException(), false).contains("VPN"))
        assertTrue(hint(UnknownHostException()).contains("MagicDNS"))
        for (error in listOf(ConnectException(), SocketTimeoutException())) assertTrue(hint(error).contains("端口"))
        assertTrue(hint(SSLException("")).contains("证书链"))
        assertTrue(hint(SSLException(""), mode = TlsMode.spki).contains("SPKI"))
        for ((status, word) in mapOf(400 to "配对码", 404 to "配对码", 401 to "撤销", 403 to "权限", 429 to "频繁"))
            assertTrue(hint(HttpFailure(status, null), false).contains(word))
    }

    @Test fun brandGuidance() {
        val groups = listOf("OPPO OnePlus realme", "Xiaomi Redmi POCO", "vivo iQOO", "Huawei HONOR", "Samsung", "generic")
        val hints = groups.map { group ->
            group.split(" ").map(DeviceGuidance::backgroundHint).distinct().single()
        }
        assertEquals(groups.size, hints.distinct().size)
        assertTrue(hints.all { it.isNotBlank() })
    }
}
