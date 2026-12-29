package com.meixu6693.dshdeck.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Device credentials only. Remote owns every on-wire cryptographic operation. */
internal class RemoteStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "remote-device-v1"))
    private val alias = "deck-remote-device-v1"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun key(): SecretKey = (store.getKey(alias, null) as? SecretKey)
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }

    @Synchronized fun load(): String? {
        if (!file.baseFile.exists()) return null
        val data = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }

    fun matches(binding: String): Boolean {
        val state = JSONObject(load() ?: return false)
        val last = state.optJSONObject("last") ?: return false
        val fields = JSONArray(binding)
        if (fields.length() != 3) return false
        val id = last.optString("deviceId")
        val member = last.optString("membershipId")
        if (id.isBlank() || member.isBlank()) return false
        if (fields.getString(0) == "web") {
            return fields.getString(1) == id && fields.getString(2) == member &&
                member.startsWith("https://")
        }
        val pin = state.optJSONObject("pins")?.optString(id)
        return !pin.isNullOrBlank() && fields.getString(0) == id &&
            fields.getString(1) == member && fields.getString(2) == pin
    }

    @Synchronized fun save(value: String) {
        require(value.length <= 256 * 1024)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(value.toByteArray())
        require(cipher.iv.size == 12)
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(data)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized fun clear() {
        file.delete()
        store.deleteEntry(alias)
    }
}
