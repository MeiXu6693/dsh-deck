package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Copies `/opt/deck-dsh-home` from the old store to a candidate store through the
 * public Appine file interface and validates the complete tree before the caller
 * is allowed to switch stores. Symlinks, permissions, hidden entries and large
 * attachments are preserved; file bytes never pass through argv or environment.
 */
internal class DshStoreMigrator(
    runtime: AppineRuntime,
    script: ByteArray,
) {
    private val fs = StoreFsClient(runtime, script)

    suspend fun migrate(old: File, fresh: File) {
        if (!old.isDirectory) return
        val manifestText = try {
            fs.run(old, "home-manifest", timeoutMs = 120_000, outputLimit = 32 shl 20)
                .output.decodeToString().replace("\r", "").trim()
        } catch (failure: IOException) {
            throw IOException("Could not inspect the current DSH home: ${failure.message}", failure)
        }
        val manifest = runCatching { Json.parseToJsonElement(manifestText).jsonObject }.getOrNull()
            ?: throw IOException("The current DSH home listing is malformed")
        if (manifest["exists"]?.jsonPrimitive?.booleanOrNull != true) return
        val entries = manifest["entries"]?.jsonArray ?: throw IOException("The current DSH home listing is incomplete")
        try {
            fs.run(fresh, "home-remove", timeoutMs = 60_000)
            fs.write(fresh, "/tmp/.deck-home-plan.json", manifestText.toByteArray(Charsets.UTF_8), 384)
            fs.run(fresh, "home-prepare", "/tmp/.deck-home-plan.json", timeoutMs = 60_000)
            for (raw in entries) {
                val entry = raw.jsonObject
                if (entry["type"]?.jsonPrimitive?.content != "file") continue
                val rel = entry["path"]?.jsonPrimitive?.content ?: throw IOException("Missing path in DSH home listing")
                val size = entry["size"]?.jsonPrimitive?.long ?: throw IOException("Missing size for $rel")
                val mode = entry["mode"]?.jsonPrimitive?.int ?: throw IOException("Missing mode for $rel")
                val path = "/opt/deck-dsh-home/$rel"
                if (size <= CHUNK_BYTES) {
                    val bytes = fs.read(old, path) ?: throw IOException("Missing source file $rel")
                    if (bytes.size.toLong() != size) throw IOException("Source file changed during migration: $rel")
                    fs.write(fresh, path, bytes, mode)
                } else {
                    var index = 0
                    var remaining = size
                    while (remaining > 0L) {
                        val wanted = minOf(CHUNK_BYTES.toLong(), remaining).toInt()
                        fs.run(old, "chunk-read", path, index.toString(), CHUNK_BYTES.toString(), timeoutMs = 90_000, outputLimit = 64)
                        val bytes = fs.read(old, "/tmp/.deck-home-chunk")
                            ?: throw IOException("Could not read a chunk of $rel")
                        if (bytes.size != wanted) throw IOException("Short chunk read for $rel")
                        fs.write(fresh, "/tmp/.deck-home-chunk", bytes, 384)
                        fs.run(fresh, "chunk-append", path, index.toString(), mode.toString(), timeoutMs = 90_000)
                        remaining -= wanted
                        index++
                    }
                }
            }
            fs.run(fresh, "home-chmod", "/tmp/.deck-home-plan.json", timeoutMs = 120_000)
            fs.run(fresh, "home-verify", "/tmp/.deck-home-plan.json", timeoutMs = 240_000)
        } catch (failure: Throwable) {
            runCatching { fs.run(fresh, "cleanup", timeoutMs = 10_000) }
            runCatching { fs.run(old, "cleanup", timeoutMs = 10_000) }
            if (failure is IOException) throw IOException("DSH home migration failed: ${failure.message}", failure)
            throw failure
        }
        fs.run(old, "cleanup", timeoutMs = 10_000)
    }

    private companion object {
        const val CHUNK_BYTES = 4 * 1024 * 1024
    }
}
