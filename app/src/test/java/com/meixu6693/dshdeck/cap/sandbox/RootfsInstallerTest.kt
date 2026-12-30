package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.i18n.ChineseTexts
import com.meixu6693.dshdeck.core.sandbox.*
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import com.meixu6693.dshdeck.harness.DshSelection
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.HarnessRuntimeIdentity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** Installer tests run against a scripted Appine driver; no native library or real store import. */
class RootfsInstallerTest {
    @get:Rule val texts = ChineseTexts()
    private class FakeDriver : AppineDriver {
        val imports = mutableListOf<String>()
        val writes = mutableListOf<String>()
        val modes = mutableMapOf<String, Int>()
        var importFailure: Exception? = null
        var selfTestOutput = "glibc 2.41\nv26.15.0/147/arm64/2.41\n"
        var selfTestExit = 0
        var failSelfTest = false
        var failProbe = false
        private var output = ByteArray(0)
        private var offset = 0
        private val id = AtomicInteger(1)

        private fun file(store: String, path: String): File = File(store, path.removePrefix("/"))

        override fun importRootfs(store: String, tarball: String) {
            importFailure?.let { throw it }
            imports += store
            File(store).mkdirs()
            file(store, BundledRuntime.image.releaseFile).apply {
                parentFile?.mkdirs()
                writeText(if (BundledRuntime.backend == GuestBackend.Janux) "3.21.3\n" else "13.2\n")
            }
            file(store, "/etc/target").mkdirs()
        }
        override fun start(store: String, tier: Int, gpu: Boolean): Long {
            if (!File(store).isDirectory) throw IOException("missing store")
            return id.getAndIncrement().toLong()
        }
        override fun openConsole(machine: Long, rows: Int, cols: Int): Int = id.getAndIncrement()
        override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int {
            // The installer runs its self-test first, then the bare-bubblewrap probe.
            val probe = argv.any { it.contains("CUA_SANDBOX_PROBE") }
            output = when {
                probe && failProbe -> "CUA_SANDBOX_PROBE {\"status\":1,\"signal\":null,\"error\":null,\"elapsedMs\":5}\n".toByteArray()
                probe -> "CUA_SANDBOX_PROBE {\"status\":0,\"signal\":null,\"error\":null,\"elapsedMs\":5}\n".toByteArray()
                failSelfTest -> "self-test failed\n".toByteArray()
                else -> selfTestOutput.toByteArray()
            }
            offset = 0
            return id.getAndIncrement()
        }
        override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) {
            val target = file(store, path)
            if (!overwrite && target.exists()) throw IOException("exists")
            target.parentFile?.mkdirs()
            target.writeBytes(data)
            writes += path
            modes[path] = mode
        }
        override fun readFile(store: String, path: String): ByteArray? = file(store, path).takeIf(File::isFile)?.readBytes()
        override fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int = count
        override fun resize(machine: Long, console: Int, rows: Int, cols: Int) {}
        override fun closeConsole(machine: Long, console: Int) {}
        override fun read(machine: Long, console: Int, buffer: ByteArray): Int {
            val remaining = output.size - offset
            if (remaining <= 0) return -1
            val n = minOf(remaining, buffer.size)
            System.arraycopy(output, offset, buffer, 0, n)
            offset += n
            return n
        }
        override fun waitFor(machine: Long, pid: Int): Int = if (failSelfTest) 1 else selfTestExit
        override fun stop(machine: Long) {}
    }

    private val engine = BundledRuntime.backend
    private val storeName = if (engine == GuestBackend.Janux) "r" else "appine-debian13-rootfs"
    private val release = engine.image.releaseFile.removePrefix("/")
    private val tmp: File = Files.createTempDirectory("inst-rootfs").toFile()
    private val dirs = SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "lib"), JVM_GATE, SandboxTree())
    private val bytes1 = "fake-rootfs-one".toByteArray()
    private val bytes2 = "fake-rootfs-two".toByteArray()
    private val state = SandboxState(
        dirs, File(tmp, "files/sandbox-settings.json"), abis = { listOf("arm64-v8a") },
        // The fake driver provisions these two synthetic archives.
        currentImage = { it.version in setOf("v1", "v2") && it.sha256 in setOf(sha(bytes1), sha(bytes2)) },
    )
    init {
        dirs.nativeDir.mkdirs()
        val input = if (engine == GuestBackend.Janux) File(requireNotNull(System.getProperty("deck.januxInput")))
            else File("src/main/jniLibs/arm64-v8a/libappine.so")
        input.copyTo(File(dirs.nativeDir, engine.library))
    }
    private val driver = FakeDriver()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun bundle(
        bytes: ByteArray = bytes1,
        version: String = "v1",
        sha256: String = sha(bytes),
        bytesDeclared: Long = bytes.size.toLong(),
        open: (() -> ByteArray)? = null,
        initialize: suspend (File) -> Unit = {},
    ) = RuntimeBundle(
        version, sha256, 64L shl 20, 1000,
        { ByteArrayInputStream(open?.invoke() ?: bytes) }, "arm64-v8a", bytesDeclared, initialize,
    )

    private fun installer(
        b: RuntimeBundle? = bundle(),
        abis: () -> List<String> = { listOf("arm64-v8a") },
        free: Long = 8L shl 30,
        client: ByteArray? = null,
    ) = RootfsInstaller(
        dirs, state, b, abis = abis, freeBytes = { free },
        guestRuntime = AppineRuntime(driver), clientScript = { client },
        syncSkills = {},
    )

    @Test
    fun alternateCompressionMustMatchItsOwnPinAndRecordTheActualDigest() = runBlocking {
        val alternate = RuntimeRecipe.Archive(sha(bytes1), bytes1.size.toLong())
        val primary = bundle(sha256 = "0".repeat(64), bytesDeclared = bytes1.size.toLong() - 1)
        val bad = primary.copy(alternate = alternate.copy(bytes = alternate.bytes + 1))
        val marker = File(dirs.root, "runtime-installed.json")
        assertTrue(runCatching { installer(bad).install { _, _ -> } }.exceptionOrNull() is IOException)
        assertFalse(marker.exists())
        // Resume an interrupted reinstall on an existing generation.
        installer(bundle(bytes = bytes2)).install { _, _ -> }
        val previous = marker.readText()
        state.markStep(InstallStep.Check)
        val good = primary.copy(alternate = alternate)
        val interrupted = runCatching {
            installer(good).install { step, _ ->
                if (step == InstallStep.Configure) throw IOException("interrupted")
            }
        }
        assertEquals("interrupted", interrupted.exceptionOrNull()?.message)
        assertEquals(previous, marker.readText())
        installer(good.copy(open = { error("archive was already verified") })).install { _, _ -> }
        assertTrue(marker.readText().contains(alternate.sha256))
        assertFalse(marker.readText().contains(primary.sha256))
    }

    @Test
    fun bootstrapFailureCannotActivateOrReplacePreviousStore() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val before = marker.readText()
        var called = false
        try {
            installer(bundle(version = "v2", initialize = { store ->
                assertEquals("$storeName.new", store.name)
                called = true
                throw IOException("apt failed")
            })).install { _, _ -> }
            throw AssertionError("expected bootstrap failure")
        } catch (_: IOException) {}
        assertTrue(called)
        assertEquals(before, marker.readText())
        assertFalse(File(dirs.root, "$storeName.new").exists())
    }

    @Test
    fun installsStoreAndWritesDigestMarker() = runBlocking {
        val steps = mutableListOf<InstallStep>()
        installer(client = "#!/usr/bin/env node\n".toByteArray()).install { s, _ -> steps += s }
        assertEquals(listOf(InstallStep.Check, InstallStep.Extract, InstallStep.Configure, InstallStep.Skills, InstallStep.Done), steps)
        assertEquals(1, driver.imports.size)
        assertTrue(driver.imports.single().endsWith("$storeName.new"))
        assertTrue(File(dirs.rootfs, "etc/deck-runtime.json").isFile)
        val markerText = File(dirs.rootfs, "etc/deck-runtime.json").readText()
        assertTrue(markerText.contains("\"rootfsSha256\":\"${sha(bytes1)}\""))
        assertTrue(markerText.contains("\"activity\":\"v1\""))
        assertTrue(File(dirs.rootfs, "etc/hosts").isFile)
        assertTrue(File(dirs.rootfs, "etc/resolv.conf").isFile)
        assertTrue(driver.writes.contains("/usr/local/bin/deck"))
        assertEquals(420, driver.modes["/etc/hosts"])
        assertEquals(493, driver.modes["/usr/local/bin/deck"])
        val marker = File(dirs.root, "runtime-installed.json")
        assertTrue(marker.isFile)
        assertTrue(marker.readText().contains("\"version\":\"v1\""))
        assertTrue(marker.readText().contains(sha(bytes1)))
        assertTrue(File(dirs.rootfs, release).exists())
        assertFalse(File(dirs.root, "import-rootfs.tar.gz").exists())
        assertFalse(File(dirs.root, "$storeName.new").exists())
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
        assertEquals("v1", state.installedVersion)
        assertEquals(InstallStep.Done, state.completedStep())
    }

    @Test
    fun corruptDigestStopsBeforeImport() = runBlocking {
        val error = assertThrows(IOException::class.java) {
            runBlocking { installer(bundle(sha256 = "0".repeat(64))).install { _, _ -> } }
        }
        assertTrue(driver.imports.isEmpty())
        assertFalse(dirs.rootfs.exists())
        assertTrue(state.status.value is SandboxStatus.Broken)
        assertEquals(InstallStep.Check, state.completedStep())
        assertTrue(error.message!!.isNotEmpty())
    }

    @Test
    fun truncatedAndOversizedAssetAreRejected() = runBlocking {
        assertThrows(IOException::class.java) {
            runBlocking { installer(bundle(open = { bytes1.copyOf(bytes1.size - 2) })).install { _, _ -> } }
        }
        assertTrue(driver.imports.isEmpty())
        assertThrows(IOException::class.java) {
            runBlocking { installer(bundle(open = { bytes1 + ByteArray(4) })).install { _, _ -> } }
        }
        assertTrue(driver.imports.isEmpty())
        assertFalse(dirs.rootfs.exists())
    }

    @Test
    fun unsupportedAbiFailsAtCheck() = runBlocking {
        assertThrows(IOException::class.java) {
            runBlocking { installer(abis = { listOf("x86_64") }).install { _, _ -> } }
        }
        assertTrue(driver.imports.isEmpty())
        assertFalse(dirs.rootfs.exists())
    }

    @Test
    fun notEnoughSpaceFailsAtCheck() = runBlocking {
        assertThrows(IOException::class.java) {
            runBlocking { installer(free = 100L shl 20).install { _, _ -> } }
        }
        assertTrue(driver.imports.isEmpty())
        assertEquals(null, state.completedStep())
        assertTrue((state.status.value as SandboxStatus.Broken).reason.contains("可用空间不足"))
    }

    @Test
    fun selfTestFailureDeletesTemporaryStoreAndMarksBroken() = runBlocking {
        driver.failSelfTest = true
        assertThrows(IOException::class.java) {
            runBlocking { installer().install { _, _ -> } }
        }
        assertEquals(1, driver.imports.size)
        assertFalse(dirs.rootfs.exists())
        assertFalse(File(dirs.root, "$storeName.new").exists())
        assertTrue(state.status.value is SandboxStatus.Broken)
    }

    @Test
    fun sandboxProbeFailureCannotActivateNewStore() = runBlocking {
        driver.failProbe = true
        val error = assertThrows(IOException::class.java) {
            runBlocking { installer().install { _, _ -> } }
        }
        assertTrue(error.message!!.contains("bubblewrap") || error.message!!.contains("import"))
        assertFalse(dirs.rootfs.exists())
        assertFalse(File(dirs.root, "$storeName.new").exists())
        assertTrue(state.status.value is SandboxStatus.Broken)
    }

    @Test
    fun upgradePreservesLegacyRuntimeAndUserFiles() = runBlocking {
        val files = listOf("rootfs/home/user/file", "rootfs.old/config", "rootfs.new/partial", "work/project/file")
        files.forEach { path ->
            File(dirs.root, path).apply { parentFile!!.mkdirs() }.writeText(path)
        }
        state.markStep(InstallStep.Done, "0.1.93")
        installer().install { _, _ -> }
        installer().install { _, _ -> }
        assertEquals(storeName, dirs.rootfs.name)
        assertTrue(File(dirs.rootfs, "etc/deck-runtime.json").isFile)
        assertEquals(1, driver.imports.size)
        files.forEach { path -> assertEquals(path, File(dirs.root, path).readText()) }
    }

    @Test
    fun interruptedLegacyInstallCannotSkipVerification() = runBlocking {
        val legacy = File(dirs.root, "rootfs/home/config")
        legacy.parentFile!!.mkdirs()
        legacy.writeText("preserved")
        state.markStep(InstallStep.Skills, "0.1.93")
        val steps = mutableListOf<InstallStep>()
        installer().install { step, _ -> steps += step }
        assertEquals(InstallStep.Check, steps.first())
        assertEquals(1, driver.imports.size)
        assertEquals("preserved", legacy.readText())
    }

    @Test
    fun upgradeFailureKeepsOldStoreButRefusesSilentFallback() = runBlocking {
        installer().install { _, _ -> }
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
        assertThrows(IOException::class.java) {
            runBlocking {
                installer(bundle(bytes = bytes2, version = "v2", sha256 = "0".repeat(64))).install { _, _ -> }
            }
        }
        assertTrue(File(dirs.rootfs, release).exists())
        assertEquals("v1", state.installedVersion)
        // A failed upgrade must not look ready and silently run the old Node.
        assertTrue(state.status.value is SandboxStatus.Broken)
        assertFalse(File(dirs.root, "$storeName.new").exists())
    }

    @Test
    fun migrationFailureAbortsSwitchAndKeepsOldStoreReady() = runBlocking {
        installer().install { _, _ -> }
        val oldHome = File(dirs.rootfs, "opt/deck-dsh-home/profile.txt")
        oldHome.parentFile!!.mkdirs()
        oldHome.writeText("old-profile")
        val error = assertThrows(IOException::class.java) {
            runBlocking {
                RootfsInstaller(
                    dirs, state, bundle(bytes = bytes2, version = "v2", sha256 = sha(bytes2)),
                    abis = { listOf("arm64-v8a") },
                    freeBytes = { 8L shl 30 }, guestRuntime = AppineRuntime(driver),
                    syncSkills = {},
                    migrate = { _, _ -> throw IOException("not enough space") },
                ).install { _, _ -> }
            }
        }
        assertTrue(error.message!!.contains("migration") || error.message!!.contains("space"))
        assertEquals("v1", state.installedVersion)
        assertTrue(state.status.value is SandboxStatus.Ready)
        assertTrue(File(dirs.rootfs, release).exists())
        assertTrue(oldHome.exists())
        assertFalse(File(dirs.root, "$storeName.new").exists())
    }

    @Test
    fun successfulMigrationCopiesUserHomeBeforeSwitch() = runBlocking {
        installer().install { _, _ -> }
        val oldHome = File(dirs.rootfs, "opt/deck-dsh-home/profile.txt")
        oldHome.parentFile!!.mkdirs()
        oldHome.writeText("old-profile")
        var calledWith: Pair<File, File>? = null
        RootfsInstaller(
            dirs, state, bundle(bytes = bytes2, version = "v2", sha256 = sha(bytes2)),
            abis = { listOf("arm64-v8a") },
            freeBytes = { 8L shl 30 }, guestRuntime = AppineRuntime(driver),
            syncSkills = {},
            migrate = { old, fresh ->
                calledWith = old to fresh
                val target = File(fresh, "opt/deck-dsh-home/profile.txt")
                target.parentFile!!.mkdirs()
                target.writeText(File(old, "opt/deck-dsh-home/profile.txt").readText())
            },
        ).install { _, _ -> }
        assertEquals(dirs.rootfs.name, calledWith!!.first.name)
        assertEquals("$storeName.new", calledWith!!.second.name)
        assertEquals("old-profile", File(dirs.rootfs, "opt/deck-dsh-home/profile.txt").readText())
        assertEquals("v2", state.installedVersion)
    }

    @Test
    fun upgradeSuccessReplacesStoreAndKeepsVersionDigest() = runBlocking {
        installer().install { _, _ -> }
        assertTrue(File(dirs.rootfs, "etc/hosts").isFile)
        installer(bundle(bytes = bytes2, version = "v2")).install { _, _ -> }
        assertEquals("v2", state.installedVersion)
        assertTrue(File(dirs.rootfs, "etc/deck-runtime.json").readText().contains(sha(bytes2)))
        assertFalse(File(dirs.root, "$storeName.old").exists())
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
    }

    @Test
    fun legacyReceiptBelongsOnlyToAppineAndAnExplicitMismatchBlocksInstallation() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val original = marker.readText()
        val backend = "\"backend\":\"${engine.id}\""
        val other = if (engine == GuestBackend.Janux) "appine" else "janux"
        assertTrue(original.contains(backend))
        marker.writeText(original.replace("$backend,", ""))
        assertEquals(engine == GuestBackend.Appine, BundledRuntime.compatibleReceipt(dirs.root) != null)
        val imports = driver.imports.size
        marker.writeText(original.replace(backend, "\"backend\":\"$other\""))
        assertTrue(BundledRuntime.compatibleReceipt(dirs.root) == null)
        assertThrows(IOException::class.java) {
            runBlocking { installer().install { _, _ -> error("Unexpected install step") } }
        }
        assertEquals(imports, driver.imports.size)
    }

    @Test
    fun corruptedEngineIsRejectedBeforeImport() {
        File(dirs.nativeDir, engine.library).writeBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) { runBlocking { installer().install { _, _ -> } } }
        assertTrue(driver.imports.isEmpty())
    }

    @Test
    fun januxUpgradeKeepsExistingFilesAndGenerationOnlyForJanux() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val generation = requireNotNull(BundledRuntime.generation(dirs.root, "v1", setOf(sha(bytes1))))
        val janux0510 = "40a4169aea81201a5a8b4e1bca098b3c3a14b6c774cf95e54f31ed1c15e99db5"
        val previous = marker.readText().replace(BundledRuntime.ENGINE_SHA256, janux0510)
        val existing = mapOf(
            "opt/deck-dsh-home/profile.txt" to "existing profile",
            "usr/local/bin/user-tool" to "custom tool",
            "workspace/project/notes.txt" to "work in progress",
        )
        existing.forEach { (path, text) ->
            val file = File(dirs.rootfs, path)
            file.parentFile!!.mkdirs()
            file.writeText(text)
        }
        marker.writeText(previous)
        state.refresh()
        if (engine == GuestBackend.Appine) {
            assertTrue(BundledRuntime.compatibleReceipt(dirs.root) == null)
            return@runBlocking
        }
        assertTrue(state.status.value is SandboxStatus.Ready)
        val imports = driver.imports.size
        installer().install { step, _ -> assertEquals(InstallStep.Done, step) }
        assertEquals(imports, driver.imports.size)
        existing.forEach { (path, text) -> assertEquals(text, File(dirs.rootfs, path).readText()) }
        assertEquals(previous, marker.readText())
        assertEquals(generation, BundledRuntime.generation(dirs.root, "v1", setOf(sha(bytes1))))
    }

    @Test
    fun unknownEngineWriterPreservesTheStoreBeforeImport() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val unknown = marker.readText().replace(BundledRuntime.ENGINE_SHA256, "a".repeat(64))
        marker.writeText(unknown)
        val imports = driver.imports.size
        val file = File(dirs.rootfs, "user-file").apply { writeText("original") }
        assertThrows(IOException::class.java) {
            runBlocking { installer().install { _, _ -> error("Unexpected install step") } }
        }
        assertEquals(imports, driver.imports.size)
        assertEquals(unknown, marker.readText())
        assertEquals("original", file.readText())
    }

    @Test
    fun missingOrCorruptProgressKeepsTheReceiptSelectionAndUserFiles() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val receipt = marker.readText()
        val progress = File(dirs.root, "state.json")
        val profile = File(dirs.rootfs, "usr/local/bin/user-tool").apply { parentFile!!.mkdirs(); writeText("tool") }
        val selection = File(dirs.root, "dsh-selection.json")
        val project = File(dirs.work, "p-demo/notes").apply { parentFile!!.mkdirs(); writeText("notes") }
        val generation = requireNotNull(BundledRuntime.generation(dirs.root, "v1", setOf(sha(bytes1))))
        val selected = DshSelection(
            generation, "1".repeat(32), HarnessRuntimeIdentity("1.0.0", sha(bytes2), HarnessChannel.Latest),
        )
        selected.save(selection)
        for (damaged in listOf(null, "{")) {
            if (damaged == null) assertTrue(progress.delete()) else progress.writeText(damaged)
            state.refresh()
            installer(bundle(open = { error("unexpected download") })).install { s, _ -> assertEquals(InstallStep.Done, s) }
            assertEquals(InstallStep.Done, state.completedStep())
            assertEquals(SandboxStatus.Ready(network = true), state.status.value)
            assertEquals(receipt, marker.readText())
            assertEquals(generation, BundledRuntime.generation(dirs.root, "v1", setOf(sha(bytes1))))
            assertEquals(selected, DshSelection.load(selection, generation))
            assertEquals("notes", project.readText())
            assertEquals("tool", profile.readText())
        }
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun damagedReceiptsCannotAuthorizeReplacementEvenWhenTheWriterMatches() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val original = marker.readText()
        val file = File(dirs.rootfs, "user-file").apply { writeText("original") }
        for (damaged in listOf(
            original.replace("installedAt", "lost"),
            original.replace(sha(bytes1), "0".repeat(64)),
            original.replace("\"v1\"", "\"unknown\""),
        )) {
            marker.writeText(damaged)
            assertThrows(IOException::class.java) {
                runBlocking { installer().install { _, _ -> error("Unexpected install step") } }
            }
            assertTrue(state.status.value is SandboxStatus.Broken)
            assertEquals(damaged, marker.readText())
            assertEquals("original", file.readText())
        }
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun pendingWorkspaceRecoveryBlocksImageReplacementButNotReuse() = runBlocking {
        installer().install { _, _ -> }
        for (name in listOf("work-journal.json", "work-journal.json.active")) {
            val journal = File(dirs.root, name).apply { writeText("pending") }
            installer().install { s, _ -> assertEquals(InstallStep.Done, s) }
            assertThrows(IOException::class.java) {
                runBlocking { installer(bundle(bytes2)).install { _, _ -> error("Unexpected install step") } }
            }
            assertEquals("pending", journal.readText())
            assertTrue(journal.delete())
        }
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun aRecordedFailureDoesNotBecomeAnImplicitRepairOrReinstall() = runBlocking {
        installer().install { _, _ -> }
        state.markBroken("failed")
        assertThrows(IOException::class.java) {
            runBlocking { installer().install { _, _ -> error("Unexpected install step") } }
        }
        assertEquals(SandboxStatus.Broken("failed"), state.status.value)
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun interruptedFirstPublicationRevalidatesTheStoreBeforeCompleting() = runBlocking {
        val marker = File(dirs.root, "runtime-installed.json")
        val pending = File(dirs.root, "import-rootfs.sha256")
        // Simulate death after renaming the verified store but before writing the host receipt.
        assertThrows(IOException::class.java) {
            runBlocking { installer().install { s, _ -> if (s == InstallStep.Done) throw IOException("interrupted") } }
        }
        assertTrue(File(dirs.root, "$storeName.new").renameTo(dirs.rootfs))
        val writer = if (engine == GuestBackend.Janux)
            "40a4169aea81201a5a8b4e1bca098b3c3a14b6c774cf95e54f31ed1c15e99db5"
        else BundledRuntime.ENGINE_SHA256
        val inside = File(dirs.rootfs, "etc/deck-runtime.json")
        pending.writeText(pending.readText().replace(BundledRuntime.ENGINE_SHA256, writer))
        val expected = inside.readText().replace(BundledRuntime.ENGINE_SHA256, writer)
        val ready = bundle(open = { error("unexpected download") })
        inside.writeText(expected.replace(sha(bytes1), sha(bytes2)))
        assertThrows(IOException::class.java) { runBlocking { installer(ready).install { _, _ -> } } }
        assertFalse(marker.exists())
        assertTrue(pending.exists())
        inside.writeText(expected)
        driver.failSelfTest = true
        assertThrows(IOException::class.java) { runBlocking { installer(ready).install { _, _ -> } } }
        assertFalse(marker.exists())
        assertTrue(pending.exists())
        assertTrue(state.status.value is SandboxStatus.Broken)
        driver.failSelfTest = false
        installer(ready).install { s, _ -> assertEquals(InstallStep.Done, s) }
        assertTrue(marker.readText().contains(writer))
        assertFalse(pending.exists())
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun cacheCleanupRunsAfterSuccessfulPublicationAndCannotFailTheInstall() = runBlocking {
        val marker = File(dirs.root, "runtime-installed.json")
        var calls = 0
        var published = false
        val b = bundle().copy(onInstalled = {
            calls++
            published = marker.isFile && state.completedStep() == InstallStep.Done
            throw IOException("cache cleanup failed")
        })
        driver.failSelfTest = true
        assertThrows(IOException::class.java) { runBlocking { installer(b).install { _, _ -> } } }
        assertEquals(0, calls)
        driver.failSelfTest = false
        installer(b).install { _, _ -> }
        assertEquals(1, calls)
        assertTrue(published)
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
    }

    @Test
    fun installWhenReadyDoesNothing() = runBlocking {
        installer().install { _, _ -> }
        val imports = driver.imports.size
        val steps = mutableListOf<InstallStep>()
        installer().install { s, _ -> steps += s }
        assertEquals(listOf(InstallStep.Done), steps)
        assertEquals(imports, driver.imports.size)
    }

    @Test
    fun resumesAfterInterruptedCheckStep() = runBlocking {
        assertThrows(IOException::class.java) {
            runBlocking {
                installer().install { step, _ -> if (step == InstallStep.Extract) throw IOException("stopped") }
            }
        }
        assertEquals(InstallStep.Check, state.completedStep())
        assertTrue(driver.imports.isEmpty())
        File(dirs.root, "$storeName.new/half").apply { parentFile?.mkdirs() }.writeText("partial")
        val steps = mutableListOf<InstallStep>()
        installer().install { s, _ -> steps += s }
        assertEquals(InstallStep.Extract, steps.first())
        assertFalse(File(dirs.root, "$storeName.new").exists())
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
        assertEquals(1, driver.imports.size)
    }

    @Test
    fun partialProgressNeverReplacesAnAlreadyPublishedMatchingStore() = runBlocking {
        installer().install { _, _ -> }
        val file = File(dirs.rootfs, "user-file").apply { writeText("kept") }
        val marker = File(dirs.root, "runtime-installed.json")
        val original = marker.readText()
        state.markStep(InstallStep.Check)
        File(dirs.root, "$storeName.new/half").apply { parentFile?.mkdirs() }.writeText("partial")
        installer(bundle(open = { error("unexpected download") })).install { s, _ -> assertEquals(InstallStep.Done, s) }
        assertEquals(1, driver.imports.size)
        assertEquals(original, marker.readText())
        assertEquals("kept", file.readText())
        assertFalse(File(dirs.root, "$storeName.new").exists())
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
    }

    @Test
    fun resetDeletesStoreAndReturnsToNotInstalled() = runBlocking {
        installer().install { _, _ -> }
        installer().reset()
        assertFalse(dirs.root.exists())
        assertEquals(SandboxStatus.NotInstalled, state.status.value)
        assertEquals(null, state.completedStep())
    }

    @Test
    fun skillFilesAreImportedWithoutPackageArchives() = runBlocking {
        dirs.skills.mkdirs()
        File(dirs.skills, "skills/a/SKILL.md").apply { parentFile?.mkdirs(); writeText("skill") }
        installer().install { _, _ -> }
        assertEquals("skill", File(dirs.rootfs, "opt/deck/skills/skills/a/SKILL.md").readText())
        assertFalse(File(dirs.rootfs, "opt/deck-pnpm").exists())
    }


    @Test fun aChangedArchiveAtTheSameVersionRequiresARealImport() = runBlocking {
        installer().install { _, _ -> }
        installer(bundle(bytes = bytes2)).install { _, _ -> }
        assertEquals(2, driver.imports.size)
        assertTrue(File(dirs.root, "runtime-installed.json").readText().contains(sha(bytes2)))
        assertTrue(File(dirs.rootfs, "etc/deck-runtime.json").readText().contains(sha(bytes2)))
    }

    @Test fun missingCandidateCannotRelabelTheLiveStore() = runBlocking {
        installer().install { _, _ -> }
        val marker = File(dirs.root, "runtime-installed.json")
        val previous = marker.readBytes()
        val next = installer(bundle(bytes = bytes2))
        assertThrows(IOException::class.java) {
            runBlocking { next.install { step, _ -> if (step == InstallStep.Done) throw IOException("stop before swap") } }
        }
        assertTrue(File(dirs.root, BundledRuntime.STORE_NAME + ".new").deleteRecursively())
        val imports = driver.imports.size
        assertTrue(marker.readBytes().contentEquals(previous))
        next.install { _, _ -> }
        assertEquals(imports + 1, driver.imports.size)
        assertTrue(File(dirs.rootfs, "etc/deck-runtime.json").readText().contains(sha(bytes2)))
    }

    @Test fun resumeAVerifiedFreshImportWithoutDownloadingItTwice() = runBlocking {
        val first = installer()
        assertThrows(IOException::class.java) {
            runBlocking { first.install { step, _ -> if (step == InstallStep.Configure) throw IOException("interrupted") } }
        }
        assertEquals(1, driver.imports.size)
        val steps = mutableListOf<InstallStep>()
        installer().install { step, _ -> steps += step }
        assertEquals(InstallStep.Configure, steps.first())
        assertEquals(1, driver.imports.size)
        assertEquals(SandboxStatus.Ready(network = true), state.status.value)
    }
}
