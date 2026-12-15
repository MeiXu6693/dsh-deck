package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.Uri
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Runtime identity for the single APK: the fixed Node 26.15.0 / DSH 0.2.2-rc.5 store
 * installed from the bundled asset. The signed-bundle installer is retained for
 * compatibility and still verifies runtime.sig before touching any file.
 */
internal class HarnessRuntime(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "harness")
    private val currentFile get() = File(dir, "active")
    private val previousFile get() = File(dir, "previous")
    private val bundledStore get() = File(context.filesDir, "sandbox/" + BundledRuntime.STORE_NAME)
    private val bundledMarker get() = File(context.filesDir, "sandbox/runtime-installed.json")

    private fun bundledReady(): Boolean {
        if (!bundledStore.isDirectory || !bundledMarker.isFile) return false
        return runCatching {
            val marker = org.json.JSONObject(bundledMarker.readText())
            marker.getString("version") == BundledRuntime.VERSION &&
                marker.getString("sha256") == BundledRuntime.SHA256 &&
                marker.getString("pnpmSha256") == BundledRuntime.PNPM_SHA256 &&
                marker.getString("libappineSha256") == BundledRuntime.LIBAPPINE_SHA256
        }.getOrDefault(false)
    }

    val installed: Boolean get() = bundledReady()
    val activeVersion: String? get() = if (bundledReady()) BundledRuntime.VERSION else null
    val activeIdentity: HarnessRuntimeIdentity? get() {
        if (!bundledReady()) return null
        val tag = runCatching { File(dir, "channel").readText().trim() }.getOrNull()
        val channel = HarnessChannel.fromTag(tag) ?: HarnessChannel.inferFromVersion(BundledRuntime.DSH_VERSION)
        return HarnessRuntimeIdentity(BundledRuntime.VERSION, BundledRuntime.SHA256, channel)
    }
    val previousVersion: String? get() = if (BuildConfig.HARNESS_PRODUCT) null
        else version(readSelection(previousFile)?.let { File(dir, it) })

    private fun version(path: File?): String? = path?.let { File(it, "version") }?.takeIf(File::isFile)
        ?.readText()?.trim()?.takeIf { it.matches(VERSION) }

    fun active(): File? = bundledStore.takeIf { bundledReady() }

    fun recordChannel(runtime: HarnessRuntimeIdentity, channel: HarnessChannel) {
        dir.mkdirs()
        val target = if (runtime.payloadSha256 == BundledRuntime.SHA256) File(dir, "channel").also { it.parentFile?.mkdirs() }
        else null
        target?.writeText(channel.tag)
    }

    suspend fun install(uri: Uri) {
        lock.withLock {
            withContext(Dispatchers.IO) {
                val key = signingKey()
                dir.mkdirs()
                val staged = Files.createTempDirectory(dir.toPath(), "import-").toFile()
                try {
                val payload = File(staged, "runtime.zip")
                val signature = context.contentResolver.openInputStream(uri)?.use { stream ->
                    ZipInputStream(stream).use { zip ->
                        require(zip.nextEntry?.name == "runtime.zip")
                        payload.outputStream().use { copyBounded(zip, it, MAX_PAYLOAD) }
                        require(zip.nextEntry?.name == "runtime.sig")
                        val signature = ByteArray(384)
                        var read = 0
                        while (read < signature.size) {
                            val count = zip.read(signature, read, signature.size - read)
                            if (count < 0) break
                            read += count
                        }
                        require(read == signature.size && zip.nextEntry == null)
                        signature
                    }
                } ?: error("Runtime bundle unavailable")
                val verifier = Signature.getInstance("SHA256withRSA").apply { initVerify(key) }
                val digest = MessageDigest.getInstance("SHA-256")
                payload.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        verifier.update(buffer, 0, size)
                        digest.update(buffer, 0, size)
                    }
                }
                require(verifier.verify(signature)) { "Runtime signature verification failed" }
                throw IllegalStateException(
                    "This single-APK build uses the bundled Node ${BundledRuntime.NODE_VERSION} / DSH ${BundledRuntime.DSH_VERSION} runtime; " +
                        "external runtime bundles are rejected after signature verification.",
                )
                } finally {
                    staged.deleteRecursively()
                }
            }
        }
    }

    /** Kept for the old npm path; it still verifies the version marker before adoption. */
    fun adopt(prepared: File): String {
        val version = checkNotNull(version(prepared)) { "Invalid Harness runtime version" }
        dir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${System.nanoTime()}:$version".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val dest = File(dir, digest)
        if (!prepared.renameTo(dest)) {
            prepared.copyRecursively(dest, overwrite = true)
            prepared.deleteRecursively()
        }
        val previous = readSelection(currentFile)
        if (previous != null && previous != digest) writeSelection(previousFile, previous)
        writeSelection(currentFile, digest)
        return version
    }

    suspend fun rollback(): Boolean = lock.withLock {
        if (BuildConfig.HARNESS_PRODUCT) return@withLock false
        withContext(Dispatchers.IO) {
            val previous = readSelection(previousFile) ?: return@withContext false
            val current = readSelection(currentFile) ?: return@withContext false
            if (previous == current || !File(dir, previous).isDirectory) return@withContext false
            writeSelection(currentFile, previous)
            writeSelection(previousFile, current)
            true
        }
    }

    private fun readSelection(file: File): String? =
        if (file.isFile) file.readText().trim().takeIf { it.matches(HASH) } else null

    private fun writeSelection(file: File, value: String) {
        nextSelection(file).writeText(value)
        Files.move(nextSelection(file).toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun nextSelection(file: File) = File(dir, "${file.name}.tmp")

    private fun copyBounded(input: InputStream, output: java.io.OutputStream, max: Long): Long {
        var count = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) return count
            count += size
            require(count <= max)
            output.write(buffer, 0, size)
        }
    }

    private companion object {
        val lock = Mutex()
        val HASH = Regex("[0-9a-f]{32,64}")
        val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")
        const val MAX_PAYLOAD = 256L * 1024 * 1024
    }
}
