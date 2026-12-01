package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.Uri
import com.meixu6693.dshdeck.BuildConfig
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

internal class HarnessRuntime(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "harness")
    private val currentFile get() = File(dir, "active")
    private val previousFile get() = File(dir, "previous")

    val installed: Boolean get() = active() != null
    val activeVersion: String? get() = version(active())
    val activeIdentity: HarnessRuntimeIdentity? get() = active()?.let { path ->
        version(path)?.let { installedVersion ->
            val tag = runCatching { File(path, "channel").readText().trim() }.getOrNull()
            val channel = HarnessChannel.fromTag(tag) ?: HarnessChannel.inferFromVersion(installedVersion)
            HarnessRuntimeIdentity(installedVersion, path.name, channel)
        }
    }
    val previousVersion: String? get() = if (BuildConfig.HARNESS_PRODUCT) null
        else version(readSelection(previousFile)?.let { File(dir, it) })

    private fun version(path: File?): String? = path?.let { File(it, "version") }?.takeIf(File::isFile)
        ?.readText()?.trim()?.takeIf { it.matches(VERSION) }

    fun active(): File? = readSelection(currentFile)?.let { File(dir, it) }?.takeIf(File::isDirectory)

    fun recordChannel(runtime: HarnessRuntimeIdentity, channel: HarnessChannel) {
        val path = active()?.takeIf { it.name == runtime.payloadSha256 }
            ?: error("The active DSH runtime changed")
        writeSelection(File(path, "channel"), channel.tag)
    }

    suspend fun install(uri: Uri) = lock.withLock {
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
                        // Android 12(API 31)没有 InputStream.readNBytes(Java 9);手工读满 384 字节。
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
                val name = digest.digest().joinToString("") { "%02x".format(it) }
                val dest = File(dir, name)
                val current = readSelection(currentFile)
                if (current == name && dest.isDirectory) return@withContext
                val candidate = if (dest.isDirectory) dest else File(staged, "unpacked").apply {
                    mkdir()
                    unpack(payload, this)
                    require(File(this, "bin/node").setExecutable(true, true))
                    require(File(this, "node_modules/@deepseek-ai/dsh/lib/bin.js").isFile)
                }
                checkNotNull(version(candidate)) { "Invalid Harness runtime version" }

                fun publish() {
                    if (candidate != dest) Files.move(candidate.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    if (!BuildConfig.HARNESS_PRODUCT) current?.let { writeSelection(previousFile, it) }
                    writeSelection(currentFile, name)
                    if (BuildConfig.HARNESS_PRODUCT) {
                        previousFile.delete()
                        dir.listFiles().orEmpty().filter { it.name != name && HASH.matches(it.name) }
                            .forEach { it.deleteRecursively() }
                    }
                }
                if (BuildConfig.HARNESS_PRODUCT) {
                    HarnessSdkSessionHost.get(context).changeRuntime { publish() }
                } else publish()
            } finally {
                staged.deleteRecursively()
            }
        }
    }

    /**
     * 把按 npm 装好的运行环境目录收进来(不是签名 bundle 那条路):
     * 移进 harness 目录、记下版本,并切成当前版本。返回版本号。
     */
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
