package com.orchbee.mobile.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import com.orchbee.mobile.protocol.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

@Serializable class Credentials(
    val origin: String, val spkiSha256: String?, val device: PairedDevice, val tlsMode: TlsMode = TlsMode.spki
) {
    init { validateEndpoint(origin, spkiSha256, tlsMode) }
}

fun validHostLabel(label: String) = label.isNotBlank() && label.none(Char::isISOControl) &&
    label.codePointCount(0, label.length) <= 80

@Serializable data class HostProfile(
    val id: String, val label: String, val origin: String, val tlsMode: TlsMode,
    val spkiSha256: String?, val device: PairedDevice, val lastConnectedAt: Long
) {
    init {
        require(id.isNotBlank() && label.isNotBlank() && label.none(Char::isISOControl))
        validateEndpoint(origin, spkiSha256, tlsMode)
    }
    fun credentials() = Credentials(origin, spkiSha256, device, tlsMode)
}

@Serializable data class HostVault(val activeId: String?, val profiles: List<HostProfile>) {
    val active get() = profiles.find { it.id == activeId }
    init {
        require(profiles.map { it.id }.distinct().size == profiles.size)
        require(if (profiles.isEmpty()) activeId == null else active != null)
    }

    fun add(credentials: Credentials, label: String? = null): HostVault {
        require(label.isNullOrBlank() || validHostLabel(label))
        val id = UUID.randomUUID().toString()
        val name = label?.trim()?.takeIf { it.isNotEmpty() } ?: credentials.origin.toHttpUrl().host
        val host = HostProfile(id, name, credentials.origin, credentials.tlsMode,
            credentials.spkiSha256, credentials.device, 0)
        return HostVault(id, profiles + host)
    }
    fun select(id: String) = copy(activeId = id)
    fun rename(label: String): HostVault {
        require(validHostLabel(label.trim()))
        return copy(profiles = profiles.map { if (it.id == activeId) it.copy(label = label.trim()) else it })
    }
    fun remove(id: String): HostVault {
        val remaining = profiles.filterNot { it.id == id }
        return HostVault(if (activeId == id) remaining.firstOrNull()?.id else activeId, remaining)
    }

    companion object {
        val empty = HostVault(null, emptyList())
        fun decode(raw: String, migrate: (HostVault) -> Unit): HostVault {
            val obj = Json.parseToJsonElement(raw).jsonObject
            if ("profiles" in obj) return Json.decodeFromJsonElement(serializer(), obj)
            val legacy = Json.decodeFromJsonElement(Credentials.serializer(), obj)
            require(legacy.tlsMode == TlsMode.spki)
            return empty.add(legacy).also(migrate)
        }
    }
}

interface CredentialStore {
    fun load(): HostVault
    fun save(vault: HostVault)
}

class SecureCredentialStore(context: Context) : CredentialStore {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val alias = "orchbee.device"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun save(vault: HostVault) {
        val key = store.getKey(alias, null) ?: KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(BLOCK_MODE_GCM)
                .setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        val data = cipher.iv + cipher.doFinal(Json.encodeToString(vault).toByteArray())
        check(prefs.edit().putString(alias, Base64.getEncoder().encodeToString(data)).commit())
    }

    override fun load(): HostVault {
        val data = Base64.getDecoder().decode(prefs.getString(alias, null) ?: return HostVault.empty)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store.getKey(alias, null), GCMParameterSpec(128, data, 0, 12))
        return HostVault.decode(cipher.doFinal(data, 12, data.size - 12).decodeToString(), ::save)
    }
}
