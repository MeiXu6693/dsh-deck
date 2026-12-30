package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.harness.stopHarnessForStoreSwitch
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import android.content.Context
import android.os.Build
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
 * Installs the verified Linux store for the selected engine:
 * check -> verify download digest and import to a temporary store -> configure (marker,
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
    private val guestRuntime: GuestRuntime = SharedGuestRuntime,
    private val clientScript: () -> ByteArray? = { null },
    private val syncSkills: suspend () -> Unit = {},
    private val migrate: suspend (old: File, fresh: File) -> Unit = { _, _ -> },
    private val beforeStoreChange: suspend () -> Unit = {},
) {
    private val backend = BundledRuntime.backend
    private val fresh get() = File(dirs.root, BundledRuntime.STORE_NAME + ".new")
    private val old get() = File(dirs.root, BundledRuntime.STORE_NAME + ".old")
    private val archive get() = File(dirs.root, "import-rootfs.tar.gz")
    // Persists the verified compression across Extract → Configure → Done, including process death.
    private val pendingHash get() = File(dirs.root, "import-rootfs.sha256")
    private val marker get() = File(dirs.root, "runtime-installed.json")

    suspend fun install(onProgress: (InstallStep, Int) -> Unit) = dirs.tree.exclusive {
        withContext(Dispatchers.IO) {
            val runtime = bundle ?: throw unsupported()
            recoverInterruptedSwap()
            state.refresh()
            val prior = BundledRuntime.compatibleReceipt(dirs.root)
            val priorVersion = prior?.version
            val completed = state.completedStep()
            val priorReady = state.status.value is SandboxStatus.Ready && completed == InstallStep.Done
            val accepted = setOfNotNull(runtime.sha256, runtime.alternate?.sha256)
            if (prior != null && prior.matches(runtime.version, accepted)) {
                // The receipt was committed after all provisioning steps. A missing or stale
                // progress record must never turn a compatible upgrade into a new import.
                if (!priorReady) {
                    // Only a publication that finished before its progress write can clear a recorded failure.
                    if (state.hasFailure) {
                        val pending = pendingImport(runtime, published = true) ?: incompatible()
                        if (completed != InstallStep.Skills || exists(fresh) || pending.writer != prior.writer ||
                            pending.source.sha256 != prior.sha256
                        ) incompatible()
                    }
                    confirmStore(prior.version, prior.sha256, prior.writer)
                    state.markStep(InstallStep.Done, prior.version)
                    runCatching { deleteReachable(fresh) }
                }
                if (!priorReady || exists(pendingHash)) afterInstall(runtime)
                onProgress(InstallStep.Done, 100)
                return@withContext
            }
            // A pending workspace writeback belongs to the live root. Only a no-op reuse
            // above, or an explicit reset, may proceed without resolving it first.
            if (exists(File(dirs.root, "work-journal.json")) || exists(File(dirs.root, "work-journal.json.active"))) {
                throw IOException(tr(R.string.install_cannot_start, "Workspace recovery pending"))
            }
            if (prior != null) {
                // Even a well-formed, wrong SHA must not authorize replacement by itself.
                confirmStore(prior.version, prior.sha256, prior.writer)
            } else if (exists(dirs.rootfs) || exists(marker)) {
                recoverFirstInstall(runtime, completed)
                onProgress(InstallStep.Done, 100)
                return@withContext
            }
            val next = completed?.let { STEPS.getOrNull(STEPS.indexOf(it) + 1) } ?: InstallStep.Check
            // Steps after extraction require the same verified candidate, including a
            // matching native runtime. An older live store is never a candidate.
            val step = when {
                next == InstallStep.Extract && priorVersion != null && priorVersion != runtime.version -> InstallStep.Check
                next.ordinal <= InstallStep.Extract.ordinal -> next
                !Files.isDirectory(fresh.toPath(), LinkOption.NOFOLLOW_LINKS) -> InstallStep.Check
                pendingSource(runtime) == null -> InstallStep.Check
                else -> next
            }
            try {
                if (step != InstallStep.Check) checkEngine(runtime)
                for (s in STEPS.drop(STEPS.indexOf(step))) {
                    onProgress(s, PERCENT.getValue(s))
                    state.installing(s.label, PERCENT.getValue(s))
                    run(s, runtime)
                    state.markStep(s, runtime.version)
                }
                runCatching { deleteReachable(old) }
                afterInstall(runtime)
            } catch (e: CancellationException) {
                state.markBroken(tr(R.string.install_interrupted))
                throw e
            } catch (e: StoreSwitchAborted) {
                deleteReachable(fresh)
                if (priorReady && priorVersion != null) state.markStep(InstallStep.Done, priorVersion)
                else state.markBroken(e.message ?: tr(R.string.install_interrupted))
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
        beforeStoreChange()
        guestRuntime.shutdownAll()
        state.resetting()
        try {
            deleteReachable(dirs.root)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.markBroken(tr(R.string.sandbox_reset_failed, e.message ?: e.javaClass.simpleName))
        } finally {
            state.cleared()
        }
    }

    private fun exists(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun incompatible(): Nothing =
        throw IOException(tr(R.string.install_cannot_start, "Runtime store compatibility unverified"))

    /** A guest marker can corroborate a host record, never establish trust on its own. */
    private fun confirmStore(version: String, hash: String, writer: String) {
        val data = guestRuntime.readFile(dirs.rootfs, "/etc/deck-runtime.json") ?: incompatible()
        val matches = runCatching {
            val fields = Json.parseToJsonElement(data.decodeToString()).jsonObject
            fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
            val sameBackend = if ("backend" in fields) text("backend") == backend.id else backend == GuestBackend.Appine
            sameBackend && text("activity") == version && text("rootfsSha256") == hash && text(backend.digestKey) == writer
        }.getOrDefault(false)
        if (!matches) incompatible()
    }

    /** Only the first publication can leave a live store without a previous receipt or backup. */
    private suspend fun recoverFirstInstall(runtime: RuntimeBundle, completed: InstallStep?) {
        if (completed != InstallStep.Skills || exists(marker) || exists(fresh) || exists(old) ||
            !Files.isDirectory(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) incompatible()
        val pending = pendingImport(runtime, published = true) ?: incompatible()
        checkEngine(runtime)
        confirmStore(pending.source.version, pending.source.sha256, pending.writer)
        verifyStore(dirs.rootfs)
        writeHostMarker(pending.source, pending.writer)
        state.markStep(InstallStep.Done, runtime.version)
        afterInstall(runtime)
    }

    private fun afterInstall(runtime: RuntimeBundle) {
        runCatching { runtime.onInstalled() }
        runCatching { pendingHash.delete() }
    }

    private data class Pending(val source: RuntimeBundle, val writer: String)

    private fun pendingSource(runtime: RuntimeBundle) = pendingImport(runtime, published = false)?.source

    private fun pendingImport(runtime: RuntimeBundle, published: Boolean): Pending? {
        if (!Files.isRegularFile(pendingHash.toPath(), LinkOption.NOFOLLOW_LINKS) || pendingHash.length() !in 1L..4096L) return null
        val fields = pendingHash.readLines()
        if (fields.size != 3 || fields[0] != runtime.version) return null
        val writer = fields[1]
        if (writer != BundledRuntime.ENGINE_SHA256 && !(published && BundledRuntime.acceptsWriter(writer))) return null
        if (fields[2] == runtime.sha256) return Pending(runtime, writer)
        val alternate = runtime.alternate?.takeIf { fields[2] == it.sha256 } ?: return null
        return Pending(runtime.copy(sha256 = alternate.sha256, bytes = alternate.bytes), writer)
    }

    private suspend fun run(s: InstallStep, runtime: RuntimeBundle) {
        when (s) {
            InstallStep.Check -> check(runtime)
            InstallStep.Extract -> extractAndVerify(runtime)
            InstallStep.Configure -> configure(checkNotNull(pendingSource(runtime)))
            InstallStep.Skills -> syncSkillsIntoStore()
            InstallStep.Done -> swap(checkNotNull(pendingSource(runtime)))
        }
    }

    private fun check(runtime: RuntimeBundle) {
        checkEngine(runtime)
        val free = freeBytes()
        // Importing the new store needs room while the old store and the archive copy coexist.
        val need = 2 * runtime.maxBytes
        if (free < need) throw IOException(tr(R.string.install_no_space, need shr 20, free / (1 shl 20)))
    }

    private fun checkEngine(runtime: RuntimeBundle) {
        if (runtime.abi.isNotEmpty() && runtime.abi !in abis()) throw unsupported()
        if (runtime.abi.isNotEmpty() && runtime.abi != BundledRuntime.ABI) throw unsupported()
        val library = dirs.lib(backend.library)
        if (!Files.isRegularFile(library.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            library.length() != BundledRuntime.ENGINE_BYTES ||
            WorkspacePaths.sha256File(library) != BundledRuntime.ENGINE_SHA256
        ) throw IOException(tr(R.string.install_cannot_start, backend.library + " is missing or invalid"))
    }

    /**
     * Copy the download while hashing it, verify size and digest, then import through the
     * upstream importRootfs interface into the temporary store directory.
     */
    private suspend fun extractAndVerify(runtime: RuntimeBundle) {
        deleteReachable(fresh)
        val digest = MessageDigest.getInstance("SHA-256")
        val limit = maxOf(runtime.bytes, runtime.alternate?.bytes ?: 0L)
        var bytes = 0L
        try {
            DigestInputStream(BufferedInputStream(runtime.open(), 1 shl 16), digest).use { input ->
                archive.outputStream().buffered().use { output ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        bytes += n
                        if (bytes > limit) throw IOException("rootfs asset is larger than recorded")
                        output.write(buf, 0, n)
                    }
                }
            }
        } catch (e: Exception) {
            archive.delete()
            if (e is CancellationException) throw e
            if (e is RuntimeDownloadFailure) throw e
            throw IOException(tr(R.string.install_unpack_failed, e.message), e)
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        val primary = bytes == runtime.bytes && actual == runtime.sha256
        val secondary = runtime.alternate?.let { bytes == it.bytes && actual == it.sha256 } == true
        if (!primary && !secondary) {
            archive.delete()
            throw IOException(tr(R.string.install_checksum))
        }
        try {
            fresh.mkdirs()
            guestRuntime.importRootfs(fresh, archive)
            runtime.initialize(fresh)
            verifyStore(fresh)
            pendingHash.writeText(listOf(runtime.version, BundledRuntime.ENGINE_SHA256, actual).joinToString("\n"))
        } catch (e: Exception) {
            archive.delete()
            deleteReachable(fresh)
            if (e is CancellationException) throw e
            if (e is RuntimeDownloadFailure) throw e
            throw IOException(tr(R.string.install_unpack_failed, e.message), e)
        } finally {
            archive.delete()
        }
    }

    /** Verify the imported store using the public file interface and a guest self-test. */
    private suspend fun verifyStore(store: File) {
        val image = backend.image
        val version = guestRuntime.readFile(store, image.releaseFile)
            ?: throw IOException("Missing guest release file")
        if (!image.releasePattern.matches(version.decodeToString().trim())) {
            throw IOException("Unexpected guest distribution, expected " + image.distro)
        }
        val guest = guestRuntime.isolated()
        try {
            val outcome = guest.run(
                store,
                listOf(
                    "/bin/sh", "-c",
                    image.verifyRelease + " && " +
                        "test -x /usr/bin/node && test -x /bin/tar && test -d /etc/target && " +
                        "test -d /opt/deck-dsh-home && test ! -e /opt/npm && test ! -e /opt/dsh && " +
                        "test ! -e /usr/bin/npm && test ! -e /usr/bin/pnpm && " +
                        "getconf GNU_LIBC_VERSION && " +
                        "/usr/bin/node -p 'process.version+\"/\"+process.versions.modules+\"/\"+process.arch+\"/\"+process.report.getReport().header.glibcVersionRuntime'",
                ),
                "/",
                GuestEnvironment.base(network = false),
                timeoutMs = 60_000,
            )
            if (outcome.exitCode != 0) {
                throw IOException("runtime self-test failed (exit ${outcome.exitCode}): ${String(outcome.output, Charsets.UTF_8).trim().take(200)}")
            }
            val text = String(outcome.output, Charsets.UTF_8).replace("\r", "")
            if (!Regex("(?m)^glibc 2\\.[0-9]+(\\.[0-9]+)?$").containsMatchIn(text)) {
                throw IOException("unexpected glibc runtime in rootfs: ${text.trim().take(120)}")
            }
            val nodePattern = "(?m)^v" + Regex.escape(BundledRuntime.NODE_DIST_VERSION) + "/" +
                BundledRuntime.NODE_ABI + "/arm64/2\\.[0-9]+(\\.[0-9]+)?$"
            if (!Regex(nodePattern).containsMatchIn(text)) {
                throw IOException("unexpected Node runtime in rootfs: ${text.trim().take(120)}")
            }
            val probe = AppineSandboxProbe.probe(store, guest)
            if (probe.status != BwrapProbeStatus.Available) {
                val detail = listOfNotNull("exit ${probe.exitCode}", probe.errorCode).joinToString(", ")
                throw IOException("bubblewrap sandbox is unavailable: ${probe.status} ($detail)")
            }
            if (backend == GuestBackend.Janux) AppineSandboxProbe.checkJanuxMounts(store, guest)
        } finally {
            guest.shutdownAll()
        }
    }

    private fun configure(runtime: RuntimeBundle) {
        val markerJson = buildJsonObject {
            put("activity", runtime.version)
            put("rootfsSha256", runtime.sha256)
            put("rootfsBytes", runtime.bytes)
            put("backend", backend.id)
            put(backend.digestKey, BundledRuntime.ENGINE_SHA256)
            put(backend.bytesKey, BundledRuntime.ENGINE_BYTES)
            put("node", BundledRuntime.NODE_VERSION)
            put("nodeVersion", BundledRuntime.NODE_DIST_VERSION)
            put("nodeAbi", BundledRuntime.NODE_ABI)
            put("distro", BundledRuntime.DISTRO)
            put("libc", BundledRuntime.LIBC)
            put("api", "android-arm64-glibc")
        }.toString().toByteArray()
        writeStoreFile(fresh, "/etc/deck-runtime.json", markerJson, 420)
        writeStoreFile(fresh, "/etc/hosts", "127.0.0.1 localhost\n::1 localhost\n".toByteArray(), 420)
        writeStoreFile(
            fresh, "/etc/resolv.conf",
            FALLBACK_DNS.joinToString("") { "nameserver $it\n" }.toByteArray(),
            420,
        )
        clientScript()?.let { writeStoreFile(fresh, "/usr/local/bin/deck", it, 493) }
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
                writeStoreFile(fresh, "/opt/deck/skills/$verified", bytes, 420)
            }
        }
    }

    private suspend fun swap(runtime: RuntimeBundle) {
        if (!Files.isDirectory(fresh.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Temporary runtime store is missing")
        }
        if (Files.isDirectory(dirs.rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            try {
                beforeStoreChange()
                migrate(dirs.rootfs, fresh)
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                throw StoreSwitchAborted(failure.message ?: "DSH user data could not be migrated", failure)
            }
        }
        guestRuntime.shutdownAll()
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
        writeHostMarker(runtime, BundledRuntime.ENGINE_SHA256)
    }

    private fun writeHostMarker(runtime: RuntimeBundle, writer: String) {
        val json = buildJsonObject {
            put("version", runtime.version)
            put("sha256", runtime.sha256)
            put("bytes", runtime.bytes)
            put("backend", backend.id)
            put(backend.digestKey, writer)
            put("node", BundledRuntime.NODE_VERSION)
            put("installedAt", System.currentTimeMillis())
        }.toString()
        val tmp = File(marker.parentFile, marker.name + ".tmp")
        tmp.outputStream().use { out ->
            out.write(json.toByteArray())
            out.fd.sync()
        }
        Files.move(tmp.toPath(), marker.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun recoverInterruptedSwap() {
        if (!exists(dirs.rootfs) && exists(old)) {
            // Never continue into cleanup if the only remaining store could not be restored.
            if (!Files.isDirectory(old.toPath(), LinkOption.NOFOLLOW_LINKS)) incompatible()
            Files.move(old.toPath(), dirs.rootfs.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private fun writeStoreFile(store: File, path: String, bytes: ByteArray, mode: Int) {
        try {
            guestRuntime.writeFile(store, path, bytes, mode)
        } catch (e: Exception) {
            throw IOException("$path cannot be written in the store (${e.message})", e)
        }
    }

    private fun unsupported() = IOException(tr(R.string.install_unsupported))

    private class StoreSwitchAborted(message: String, cause: Throwable) : IOException(message, cause)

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
            val migrateScript = app.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            return RootfsInstaller(
                dirs, SandboxState.get(app), RuntimeBundle.bundled(app),
                clientScript = { app.assets.open("sandbox/deck").use { it.readBytes() } },
                syncSkills = { SkillsSync.sync(dirs) },
                migrate = { old: File, fresh: File ->
                    DshStoreMigrator(SharedGuestRuntime, migrateScript).migrate(old, fresh)
                },
                beforeStoreChange = { stopHarnessForStoreSwitch(app) },
            )
        }
    }
}
