package com.orchbee.mobile.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import com.orchbee.mobile.protocol.*
import kotlinx.serialization.*
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

@Serializable class Credentials(val origin: String, val spkiSha256: String, val device: PairedDevice)

interface CredentialStore {
    fun load(): Credentials?
    fun save(credentials: Credentials)
    fun clear()
}

class SecureCredentialStore(context: Context) : CredentialStore {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)
    private val alias = "orchbee.device"
    private val store get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun save(credentials: Credentials) {
        val key = store.getKey(alias, null) ?: KeyGenerator.getInstance(KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(BLOCK_MODE_GCM)
                .setEncryptionPaddings(ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == 12)
        val data = cipher.iv + cipher.doFinal(Json.encodeToString(credentials).toByteArray())
        check(prefs.edit().putString(alias, Base64.getEncoder().encodeToString(data)).commit())
    }

    override fun load(): Credentials? {
        val data = Base64.getDecoder().decode(prefs.getString(alias, null) ?: return null)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store.getKey(alias, null), GCMParameterSpec(128, data, 0, 12))
        return Json.decodeFromString(cipher.doFinal(data, 12, data.size - 12).decodeToString())
    }

    override fun clear() {
        store.deleteEntry(alias)
        check(prefs.edit().remove(alias).commit())
    }
}
