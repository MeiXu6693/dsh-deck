package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.GuestCommandOutcome
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs the fixed DSH-home helper inside one guest store. The helper is the only
 * place that touches store metadata; contents move through the public file API.
 */
internal class StoreFsClient(
    private val runtime: GuestRuntime,
    private val script: ByteArray,
) {
    private val scriptPath = "/tmp/.deck-store-fs.cjs"

    suspend fun run(
        store: File,
        command: String,
        vararg args: String,
        timeoutMs: Long = 30_000,
        outputLimit: Int = 1 shl 20,
    ): GuestCommandOutcome {
        withContext(Dispatchers.IO) {
            runtime.writeFile(store, scriptPath, script, 420, overwrite = true)
        }
        val outcome = runtime.run(
            store,
            listOf("/usr/bin/node", scriptPath, command, *args),
            "/",
            GuestEnvironment.base(network = false),
            timeoutMs,
            outputLimit,
        )
        if (outcome.timedOut) throw IOException("DSH store operation timed out: $command")
        if (outcome.exitCode != 0) {
            val detail = String(outcome.output, Charsets.UTF_8).replace("\r", "").trim().take(300)
            throw IOException("DSH store operation failed ($command, exit ${outcome.exitCode}): $detail")
        }
        return outcome
    }

    suspend fun exec(store: File, storePath: String) {
        if (storePath != "/tmp/.deck-store-fs.cjs") error("Invalid helper path")
        withContext(Dispatchers.IO) {
            runtime.writeFile(store, storePath, script, 420, overwrite = true)
        }
    }

    suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int = 384) {
        withContext(Dispatchers.IO) { runtime.writeFile(store, path, bytes, mode, overwrite = true) }
    }

    suspend fun read(store: File, path: String): ByteArray? =
        withContext(Dispatchers.IO) { runtime.readFile(store, path) }
}
