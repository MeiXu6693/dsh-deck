package com.wangzan101.mika.harness

import android.content.Context
import android.net.Uri
import com.wangzan101.mika.BuildConfig
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class HarnessRuntime(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "harness")
    private val currentFile get() = File(dir, "active")
    private val previousFile get() = File(dir, "previous")

    val installed: Boolean get() = active() != null
    val activeVersion: String? get() = version(active())
    val previousVersion: String? get() = version(readSelection(previousFile)?.let { File(dir, it) })

    private fun version(path: File?): String? = path?.let { File(it, "version") }?.takeIf(File::isFile)
        ?.readText()?.trim()?.takeIf { it.matches(VERSION) }

    fun active(): File? = readSelection(currentFile)?.let { File(dir, it) }?.takeIf(File::isDirectory)

    suspend fun install(uri: Uri) = lock.withLock {
        withContext(Dispatchers.IO) {
            val key = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(BuildConfig.HARNESS_RUNTIME_PUBLIC_KEY)),
            )
            dir.mkdirs()
            val staged = Files.createTempDirectory(dir.toPath(), "import-").toFile()
            try {
                val payload = File(staged, "runtime.zip")
                val signature = context.contentResolver.openInputStream(uri)?.use { stream ->
                    ZipInputStream(stream).use { zip ->
                        require(zip.nextEntry?.name == "runtime.zip")
                        payload.outputStream().use { copyBounded(zip, it, MAX_PAYLOAD) }
                        require(zip.nextEntry?.name == "runtime.sig")
                        zip.readNBytes(385).also { require(it.size == 384 && zip.nextEntry == null) }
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
                val name = digest.digest().joinToString("") { "%02x".format(it) }
                val dest = File(dir, name)
                if (!dest.exists()) {
                    val unpacked = File(staged, "unpacked").apply { mkdir() }
                    unpack(payload, unpacked)
                    require(File(unpacked, "bin/node").setExecutable(true, true))
                    require(File(unpacked, "node_modules/@deepseek-ai/dsh/lib/bin.js").isFile)
                    require(File(unpacked, "version").readText().trim().matches(VERSION))
                    Files.move(unpacked.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
                val current = readSelection(currentFile)
                if (current != name) {
                    current?.let { writeSelection(previousFile, it) }
                    writeSelection(currentFile, name)
                }
            } finally {
                staged.deleteRecursively()
            }
        }
    }

    suspend fun rollback(): Boolean = lock.withLock {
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
        val next = File(dir, "${file.name}.tmp")
        next.writeText(value)
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun unpack(payload: File, root: File) {
        var budget = MAX_UNPACKED
        var entries = 0
        ZipInputStream(payload.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 100_000)
                val name = entry.name.removeSuffix("/")
                require(name.split('/').none { it.isEmpty() || it == "." || it == ".." } && '\\' !in name)
                val target = File(root, name)
                if (entry.isDirectory) target.mkdirs()
                else {
                    target.parentFile?.mkdirs()
                    require(target.createNewFile())
                    budget -= target.outputStream().use { copyBounded(zip, it, budget) }
                }
            }
        }
    }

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
        val HASH = Regex("[0-9a-f]{64}")
        val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")
        const val MAX_PAYLOAD = 256L * 1024 * 1024
        const val MAX_UNPACKED = 768L * 1024 * 1024
    }
}
