package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineCommandOutcome
import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import com.meixu6693.dshdeck.core.sandbox.NativeAppineDriver
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.sandbox.AppineDriver
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import android.content.Context
import android.os.Build
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** UI step names are kept from the previous installer. */
internal val InstallStep.label: String get() = when (this) {
    InstallStep.Check -> tr(R.string.install_check)
    InstallStep.Extract -> tr(R.string.install_extract)
    InstallStep.Configure -> tr(R.string.install_configure)
    InstallStep.Skills -> tr(R.string.install_skills)
    InstallStep.Done -> tr(R.string.result_completed)
}

/**
 * Installs the bundled Appine rootfs store:
 * check -> verify asset digest and import to a temporary store -> configure (pnpm, marker,
 * resolv.conf, client script) -> sync skills -> atomically switch the versioned store.
 *
 * The old store stays in place until the new store has been verified. A failure keeps the
 * recoverable data and marks the state Broken; commands then refuse to run rather than
 * silently falling back to an older Node.
 */
class RootfsInstaller internal constructor(
    private val dirs: SandboxDirs,
    private val state: SandboxState,
    private val bundle: RuntimeBundle?,
    private val abis: () -> List<String> = { Build.SUPPORTED_ABIS.toList() },
    private val freeBytes: () -> Long = { dirs.root.parentFile?.usableSpace ?: 0L },
    private val driver: AppineDriver = NativeAppineDriver,
    private val runtime: AppineRuntime = SharedAppineRuntime,
    /** pnpm.zip bytes; null in unit tests that do not need the package manager. */
    private val pnpmAsset: (() -> ByteArray?)? = null,
    private val clientScript: () -> ByteArray? = { null },
    private val syncSkills: suspend () -> Unit = {},
) {
    private val fresh get() = File(dirs.root, BundledRuntime.STORE_NAME + ".new")
    private val old get() = File(dirs.root, BundledRuntime.STORE_NAME + ".old")
    private val archive get() = File(dirs.root, "import-rootfs.tar.gz")
    private val marker get() = File(dirs.root, "runtime-installed.json")

    suspend fun install(onProgress: (InstallStep, Int) -> Unit) = dirs.tree.exclusive {
        withContext(Dispatchers.IO) {
            val runtime = bundle ?: throw unsupported()
            recoverInterruptedSwap()
            val upToDate = state.installedVersion == runtime.version
            if (state.completedStep() == InstallStep.Done && state.status.value is SandboxStatus.Ready && upToDate &&
                Files.isDirectory(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.isFile
            ) {
                runCatching { deleteReachable(old) }
                runCatching { deleteReachable(fresh) }
                onProgress(InstallStep.Done, 100)
                return@withContext
            }
            var step = state.completedStep()?.let { done -> STEPS.getOrNull(STEPS.indexOf(done) + 1) } ?: InstallStep.Check
            // A legacy or different build may have been interrupted at any step.
            // Its staging directory and progress cannot be reused for this bundle.
            if (!upToDate || state.completedStep() == InstallStep.Done) step = InstallStep.Check
            try {
                for (s in STEPS.drop(STEPS.indexOf(step))) {
                    onProgress(s, PERCENT.getValue(s))
                    state.installing(s.label, PERCENT.getValue(s))
                    run(s, runtime)
                    state.markStep(s, runtime.version)
                }
            } catch (e: CancellationException) {
                state.markBroken(tr(R.string.install_interrupted))
                throw e
            } catch (e: Exception) {
                state.markBroken(e.message ?: e.javaClass.simpleName)
                throw e
            } finally {
                state.cleared()
            }
        }
    }

    suspend fun reset() = dirs.exclusiveWrite {
        runtime.shutdownAll()
        state.resetting()
        try {
            deleteReachable(dirs.root)
            deleteReachable(dirs.tmp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.markBroken(tr(R.string.sandbox_reset_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            state.cleared()
        }
    }

    private suspend fun run(s: InstallStep, runtime: RuntimeBundle) {
        when (s) {
            InstallStep.Check -> check(runtime)
            InstallStep.Extract -> extractAndVerify(runtime)
            InstallStep.Configure -> configure(runtime)
            InstallStep.Skills -> syncSkillsIntoStore()
            InstallStep.Done -> swap(runtime)
        }
    }

    private fun check(runtime: RuntimeBundle) {
        if (runtime.abi.isNotEmpty() && runtime.abi !in abis()) throw unsupported()
        if (runtime.abi.isNotEmpty() && runtime.abi != BundledRuntime.ABI) throw unsupported()
        val free = freeBytes()
        // Importing the new store needs room while the old store and the archive copy coexist.
        val need = 2 * runtime.maxBytes
        if (free < need) throw IOException(tr(R.string.install_no_space, need shr 20, free / (1 shl 20)))
        if (!File(dirs.nativeDir, "libappine.so").isFile) {
            throw IOException(tr(R.string.install_cannot_start, "libappine.so is missing from the APK"))
        }
    }

    /**
     * Copy the asset while hashing it, verify size and digest, then import through the
     * upstream importRootfs interface into the temporary store directory.
     */
    private fun extractAndVerify(runtime: RuntimeBundle) {
        deleteReachable(fresh)
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        try {
            DigestInputStream(BufferedInputStream(runtime.open(), 1 shl 16), digest).use { input ->
                archive.outputStream().buffered().use { output ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        bytes += n
                        if (bytes > runtime.bytes) throw IOException("rootfs asset is larger than recorded")
                        output.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            archive.delete()
            throw IOException(tr(R.string.install_unpack_failed, e.message), e)
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (bytes != runtime.bytes || actual != runtime.sha256) {
            archive.delete()
            throw IOException(tr(R.string.install_checksum))
        }
        try {
            fresh.mkdirs()
            driver.importRootfs(fresh.absolutePath, archive.absolutePath)
            verifyStore(fresh, runtime, driver, runtime)
        } catch (e: Exception) {
            archive.delete()
            deleteReachable(fresh)
            throw IOException(tr(R.string.install_unpack_failed, e.message), e)
        } finally {
            archive.delete()
        }
    }

    /** Verify the imported store using the public file interface and a guest self-test. */
    private fun verifyStore(store: File, bundle: RuntimeBundle, driver: AppineDriver, runtime: RuntimeBundle) {
        val alpine = readStoreFile(store, "/etc/alpine-release", driver)
            ?: throw IOException("imported store has no /etc/alpine-release")
        if (alpine.toString(Charsets.UTF_8).trim().isEmpty()) throw IOException("invalid /etc/alpine-release")
        val pkg = readStoreFile(store, "/opt/dsh/package.json", driver)
            ?: throw IOException("imported store has no /opt/dsh/package.json")
        val pkgText = pkg.toString(Charsets.UTF_8)
        if (!pkgText.contains(BundledRuntime.DSH_VERSION)) throw IOException("unexpected DSH version in rootfs")
        // Guest self-test: runs inside the imported store, checks Node ABI, Koffi musl module
        // and the startup target directory (/etc/target). This also exercises the exact binary.
        val outcome = kotlinx.coroutines.runBlocking {
            AppineRuntime(driver).run(
                store,
                listOf(
                    "/bin/sh", "-c",
                    "test -f /usr/bin/node && test -f /opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js && " +
                        "test -f /opt/dsh/node_modules/@koromix/koffi-linux-arm64/musl_arm64/koffi.node && " +
                        "test -d /etc/target && " +
                        "cd /opt/dsh && node -e \"const k=require('koffi'); " +
                        "if(k.version!=='3.1.3'||!Object.keys(require.cache).some(p=>p.endsWith('/musl_arm64/koffi.node'))) process.exit(42); " +
                        "process.stdout.write(process.version+'/'+process.versions.modules+'\\n')\"",
                ),
                "/",
                AppineEnvironment.base(network = false),
                timeoutMs = 60_000,
            )
        }
        if (outcome.exitCode != 0) {
            throw IOException("runtime self-test failed (exit ${outcome.exitCode}): ${String(outcome.output, Charsets.UTF_8).trim().take(200)}")
        }
        val text = String(outcome.output, Charsets.UTF_8).replace("\r", "")
        if (!text.contains("v${BundledRuntime.NODE_VERSION}/${BundledRuntime.NODE_ABI}")) {
            throw IOException("unexpected Node runtime in rootfs: ${text.trim().take(120)}")
        }
    }

    private fun configure(runtime: RuntimeBundle) {
        val markerJson = buildJsonObject {
            put("activity", runtime.version)
            put("rootfsSha256", runtime.sha256)
            put("rootfsBytes", runtime.bytes)
            put("pnpmSha256", BundledRuntime.PNPM_SHA256)
            put("pnpmBytes", BundledRuntime.PNPM_BYTES)
            put("libappineSha256", BundledRuntime.LIBAPPINE_SHA256)
            put("libappineBytes", BundledRuntime.LIBAPPINE_BYTES)
            put("node", BundledRuntime.NODE_VERSION)
            put("nodeAbi", BundledRuntime.NODE_ABI)
            put("dsh", BundledRuntime.DSH_VERSION)
            put("koffi", BundledRuntime.KOFFI_VERSION)
            put("api", "android-arm64-musl")
        }.toString().toByteArray()
        writeStoreFile(fresh, "/etc/deck-runtime.json", markerJson, 420, driver)
        writeStoreFile(fresh, "/etc/hosts", "127.0.0.1 localhost\n::1 localhost\n".toByteArray(), 420, driver)
        writeStoreFile(
            fresh, "/etc/resolv.conf",
            FALLBACK_DNS.joinToString("") { "nameserver $it\n" }.toByteArray(),
            420, driver,
        )
        clientScript()?.let { writeStoreFile(fresh, "/usr/local/bin/deck", it, 493, driver) }
        pnpmAsset?.invoke()?.let { zip ->
            val actual = WorkspacePaths.sha256(zip)
            require(zip.size.toLong() == BundledRuntime.PNPM_BYTES && actual == BundledRuntime.PNPM_SHA256) {
                "pnpm asset digest mismatch"
            }
            extractPnpm(fresh, zip)
        }
    }

    private fun extractPnpm(store: File, zipBytes: ByteArray) {
        var entries = 0
        var total = 0L
        ZipInputStream(zipBytes.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > 20_000) throw IOException("pnpm asset has too many entries")
                val name = entry.name.removeSuffix("/")
                if (name.isEmpty() || name.startsWith('/') || name.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
                    throw IOException("invalid pnpm entry: ${entry.name}")
                }
                if (entry.isDirectory) continue
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > 128L shl 20) throw IOException("pnpm asset is too large")
                    out.write(buf, 0, n)
                }
                writeStoreFile(store, "/opt/deck-pnpm/$name", out.toByteArray(), 420, driver)
            }
        }
    }

    private suspend fun syncSkillsIntoStore() {
        syncSkills()
        // Copy the host-side skill directory into the store so /opt/deck/skills matches the APK.
        if (!dirs.skills.isDirectory) return
        val base = dirs.skills.toPath()
        Files.walk(base).use { paths ->
            for (path in paths) {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
                val rel = base.relativize(path).joinToString("/") { it.fileName.toString() }
                val verified = WorkspacePaths.normalize(rel)
                val bytes = dirs.gate.openRead(dirs.skills, verified).use { g ->
                    if (g.size > 8L shl 20) throw IOException("skill file is too large")
                    g.read(0, g.size.toInt())
                }
                writeStoreFile(fresh, "/opt/deck/skills/$verified", bytes, 420, driver)
            }
        }
    }

    private fun swap(runtime: RuntimeBundle) {
        if (!Files.isDirectory(fresh.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isDirectory(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                // Already swapped in an interrupted Done step.
                writeHostMarker(runtime)
                runCatching { deleteReachable(old) }
                return
            }
            throw IOException("temporary runtime store is missing")
        }
        this.runtime.shutdownAll()
        deleteReachable(old)
        if (Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            Files.move(dirs.rootfs.toPath(), old.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        try {
            Files.move(fresh.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (failure: Exception) {
            // Restore the previous store so the device is not left without a runtime.
            if (!Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                Files.isDirectory(old.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                runCatching { Files.move(old.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE) }
            }
            throw failure
        }
        writeHostMarker(runtime)
        deleteReachable(old)
    }

    private fun writeHostMarker(runtime: RuntimeBundle) {
        val json = buildJsonObject {
            put("version", runtime.version)
            put("sha256", runtime.sha256)
            put("bytes", runtime.bytes)
            put("pnpmSha256", BundledRuntime.PNPM_SHA256)
            put("libappineSha256", BundledRuntime.LIBAPPINE_SHA256)
            put("node", BundledRuntime.NODE_VERSION)
            put("dsh", BundledRuntime.DSH_VERSION)
            put("koffi", BundledRuntime.KOFFI_VERSION)
            put("installedAt", System.currentTimeMillis())
        }.toString()
        val tmp = File(marker.parentFile, marker.name + ".tmp")
        tmp.writeText(json)
        Files.move(tmp.toPath(), marker.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun recoverInterruptedSwap() {
        if (!Files.exists(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.isDirectory(old.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) {
            // Process died between renaming old and installing new: put the old store back.
            runCatching { Files.move(old.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE) }
        }
    }

    private fun writeStoreFile(store: File, path: String, bytes: ByteArray, mode: Int, driver: AppineDriver) {
        try {
            driver.writeFile(store.absolutePath, path, bytes, mode, true, 0, 0)
        } catch (e: Exception) {
            throw IOException("$path cannot be written in the store (${e.message})", e)
        }
    }

    private fun readStoreFile(store: File, path: String, driver: AppineDriver): ByteArray? = try {
        driver.readFile(store.absolutePath, path)
    } catch (e: IOException) {
        null
    }

    private fun unsupported() = IOException(tr(R.string.install_unsupported))

    private fun deleteReachable(dir: File) {
        val parent = dir.parentFile ?: return
        if (!parent.isDirectory) return
        dirs.gate.deleteTree(parent, dir.name)
    }

    companion object {
        private val STEPS = InstallStep.entries.toList()
        private val PERCENT = mapOf(
            InstallStep.Check to 0, InstallStep.Extract to 5, InstallStep.Configure to 85, InstallStep.Skills to 92, InstallStep.Done to 100,
        )

        fun create(context: Context): RootfsInstaller {
            val app = context.applicationContext
            val dirs = SandboxDirs(app)
            return RootfsInstaller(
                dirs, SandboxState.get(app), RuntimeBundle.bundled(app),
                pnpmAsset = { app.assets.open(BundledRuntime.PNPM_ASSET).use { it.readBytes() } },
                clientScript = { app.assets.open("sandbox/deck").use { it.readBytes() } },
                syncSkills = { SkillsSync.sync(dirs) },
            )
        }
    }
}
