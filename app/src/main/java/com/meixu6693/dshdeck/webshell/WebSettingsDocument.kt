package com.meixu6693.dshdeck.webshell

import android.content.Context
import com.meixu6693.dshdeck.harness.HarnessSkillLibrary
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONObject

/** File operations for the main-frame Bridge editor. Callers never supply a path. */
internal object WebSettingsDocument {
    private const val MAX_SETTINGS_BYTES = 1024 * 1024

    const val FILE_NAME = "cordis.patch.yml"

    fun parse(raw: String): JSONObject? =
        runCatching {
            check(raw.length <= 6 * MAX_SETTINGS_BYTES + 256)
            JSONObject(raw).also { it.getInt("id") }
        }.getOrNull()

    @Synchronized
    fun handle(context: Context, request: JSONObject): String {
        val response = JSONObject().put("id", request.getInt("id"))
        return runCatching {
            val file = profileDocument(context)
            val current = read(file)
            val revision = revisionOf(current)
            when (request.getString("action")) {
                "read" -> response.put("ok", true).put("text", current.orEmpty()).put("revision", revision)
                "save" -> {
                    if (request.getString("revision") != revision) {
                        response.put("ok", false).put("error", "changed")
                    } else {
                        val draft = request.getString("text")
                        if (draft != current.orEmpty()) write(file, draft)
                        response.put("ok", true)
                    }
                }
                else -> response.put("ok", false)
            }
        }.getOrElse { response.put("ok", false) }.toString()
    }

    @Synchronized
    fun export(context: Context): ByteArray = readBytes(profileDocument(context)) ?: byteArrayOf()

    private fun profileDocument(context: Context): File =
        File(HarnessSkillLibrary.hostHome(context).canonicalFile, "profiles/web/$FILE_NAME")

    private fun read(file: File): String? = readBytes(file)?.decodeToString()

    private fun readBytes(file: File): ByteArray? {
        check(file.canonicalFile == file)
        if (!file.exists()) return null
        check(file.isFile && file.length() <= MAX_SETTINGS_BYTES)
        return file.readBytes()
    }

    private fun revisionOf(text: String?): String =
        text?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
            ?: "missing"

    private fun write(file: File, text: String) {
        check(file.canonicalFile == file)
        val bytes = text.toByteArray()
        check(bytes.size <= MAX_SETTINGS_BYTES)
        val temp = Files.createTempFile(file.toPath().parent, ".deck-settings-", ".tmp")
        try {
            Files.write(temp, bytes)
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }
}
