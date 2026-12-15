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

/** The APK supplies the Appine base. DSH is selected only after a verified npm install. */
internal class HarnessRuntime(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "harness")
    private val currentFile get() = File(dir, "active")
    private val previousFile get() = File(dir, "previous")
    private val bundledStore get() = File(context.filesDir, "sandbox/" + BundledRuntime.STORE_NAME)
    private val bundledMarker get() = File(context.filesDir, "sandbox/runtime-installed.json")

    private val selectionFile get() = File(context.filesDir, "sandbox/dsh-selection.json")

    internal fun generation(): String? {
        if (!bundledStore.isDirectory || !bundledMarker.isFile) return null
        return runCatching {
            val marker = org.json.JSONObject(bundledMarker.readText())
            require(marker.getString("version") == BundledRuntime.VERSION &&
                marker.getString("sha256") == BundledRuntime.SHA256 &&
                marker.getString("libappineSha256") == BundledRuntime.LIBAPPINE_SHA256)
            BundledRuntime.SHA256 + "-" + marker.getLong("installedAt")
        }.getOrNull()
    }

    val selection: DshSelection? get() = generation()?.let { DshSelection.load(selectionFile, it) }
    val installed: Boolean get() = selection != null
    val activeVersion: String? get() = activeIdentity?.version
    val activeIdentity: HarnessRuntimeIdentity? get() = selection?.identity

    fun activate(candidate: DshSelection) = synchronized(selectionLock) {
        check(candidate.generation == generation()) { "Appine store changed during installation" }
        candidate.save(selectionFile)
    }

    val previousVersion: String? get() = if (BuildConfig.HARNESS_PRODUCT) null
        else version(readSelection(previousFile)?.let { File(dir, it) })

    private fun version(path: File?): String? = path?.let { File(it, "version") }?.takeIf(File::isFile)
        ?.readText()?.trim()?.takeIf { it.matches(VERSION) }

    fun active(): File? = bundledStore.takeIf { installed }

    fun recordChannel(runtime: HarnessRuntimeIdentity, channel: HarnessChannel) = synchronized(selectionLock) {
        val active = checkNotNull(selection)
        check(active.identity == runtime)
        activate(active.copy(identity = runtime.copy(channel = channel)))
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
                    "This single-APK build uses the bundled Node ${BundledRuntime.NODE_VERSION} runtime; " +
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
        val selectionLock = Any()
        val lock = Mutex()
        val HASH = Regex("[0-9a-f]{32,64}")
        val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")
        const val MAX_PAYLOAD = 256L * 1024 * 1024
    }
}
