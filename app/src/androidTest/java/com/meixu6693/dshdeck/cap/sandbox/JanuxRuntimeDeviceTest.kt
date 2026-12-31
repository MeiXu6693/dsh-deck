package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Intent
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.harness.DshInstall
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor.deleteTree
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import com.meixu6693.dshdeck.harness.DshConfigRead
import com.meixu6693.dshdeck.harness.DshHomeStore
import com.meixu6693.dshdeck.harness.DshHomeStores
import com.meixu6693.dshdeck.harness.HarnessAlarm
import com.meixu6693.dshdeck.harness.HarnessHost
import com.meixu6693.dshdeck.harness.HarnessRuntime
import com.meixu6693.dshdeck.harness.openDshHomeStoreForTest
import com.meixu6693.dshdeck.setup.BootRestoreReceiver
import com.meixu6693.dshdeck.webshell.WebSettingsDocument
import com.meixu6693.dshdeck.webshell.CloseReason
import com.meixu6693.dshdeck.webshell.HostState
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Offline device checks for the development APK. */
abstract class DevRuntimeTest {
    @org.junit.Before
    fun requireDevPackage() {
        assertEquals("com.meixu6693.dshdeck.dev", context.packageName)
        assertEquals(context.packageName + ".test", InstrumentationRegistry.getInstrumentation().context.packageName)
    }

    protected fun copyStore(source: File, target: File) {
        target.parentFile!!.mkdirs()
        val process = ProcessBuilder("/system/bin/cp", "-a", source.absolutePath, target.absolutePath)
            .redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { input -> while (input.readLine() != null) Unit }
        assertEquals("runtime copy failed", 0, process.waitFor())
    }

    protected suspend fun withRuntimeCopy(block: suspend (SandboxDirs, JanuxRuntime) -> Unit) {
        val base = SandboxDirs(context)
        val root = File(context.filesDir, "runtime-check-${UUID.randomUUID()}").canonicalFile
        check(root.parentFile == context.filesDir.canonicalFile && root.mkdir())
        val dirs = SandboxDirs(root, base.nativeDir, base.gate, SandboxTree())
        val runtime = JanuxRuntime(dirs.lib(BundledRuntime.LIBRARY), dirs.rootfs, dirs.gate)
        try {
            copyStore(base.rootfs, dirs.rootfs)
            block(dirs, runtime)
        } finally {
            runtime.shutdownAll()
            deleteTree(root)
        }
    }

    protected fun pinnedPackage(name: String): String {
        val bytes = context.assets.open(DshInstall.LOCK_ASSET).use { it.readBytes() }
        return org.json.JSONObject(bytes.decodeToString()).getJSONObject("packages").getJSONObject("")
            .getJSONObject("dependencies").getString(name)
    }

    protected fun requireReady() {
        val status = SandboxState.get(context).status.value
        assertTrue("runtime must be installed before this test: $status", status is SandboxStatus.Ready)
    }

    protected val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    protected val sandbox get() = AndroidSandbox(context, SandboxState.get(context))
}

@RunWith(AndroidJUnit4::class)
class JanuxRuntimeDeviceTest : DevRuntimeTest() {

    @Test
    fun prepareDevRuntime() = runBlocking {
        val current = sandbox.awaitReady(300_000)
        assertTrue("dev runtime initialization failed: $current", current is SandboxStatus.Ready)
        requireReady()
    }

    @Test
    fun guestIdentityAndEnvironment() = runBlocking {
        requireReady()
        val env = GuestEnvironment.base(home = "/tmp/guest home", network = false,
            extra = mapOf("NIX_CONFIG" to "host", "ANDROID_ROOT" to "/system"))
        val result = SharedGuestRuntime.run(SandboxDirs(context).rootfs,
            listOf("/bin/sh", "-c", "echo \"$(id -u):$(id -g):\$USER:\$HOME:\$PWD:\$NIX_CONFIG\$ANDROID_ROOT\""),
            "/tmp", env, 15_000)
        assertEquals(0, result.exitCode)
        assertEquals("0:0:root:/tmp/guest home:/tmp:", result.output.decodeToString().trim())
    }

    @Test
    fun argvExitStatusAndTimeout() = runBlocking {
        requireReady()
        val s = sandbox
        val started = android.os.SystemClock.elapsedRealtime()
        val uptime = android.os.SystemClock.uptimeMillis()
        fun stage(name: String) {
            val info = android.os.Bundle()
            info.putString("deckStage", name + " elapsed=" + (android.os.SystemClock.elapsedRealtime() - started) +
                " awake=" + (android.os.SystemClock.uptimeMillis() - uptime))
            InstrumentationRegistry.getInstrumentation().sendStatus(2, info)
        }
        val runtime = SharedGuestRuntime
        val env = GuestEnvironment.base(network = false)
        val dirs = SandboxDirs(context)
        val variant = InstrumentationRegistry.getArguments().getString("timer")
        stage("exit7.start")
        val r = s.run(
            "janux-device",
            listOf("/bin/sh", "-lc", "printf '<%s>' \"\$1\" \"\$2\"; printf '[%s]' \"\$3\"; exit 7", "sh", "a b", "中文", ""),
            null, 30_000,
        ) {}
        stage("exit7.done code=" + r.exitCode)
        assertEquals(r.output, 7, r.exitCode)
        assertTrue(r.output, r.output.contains("<a b>"))
        assertTrue(r.output, r.output.contains("<中文>"))
        assertTrue(r.output, r.output.contains("[]"))
        stage("timeout.start")
        if (variant == "host" || variant == "original") {
            val timed = runtime.run(dirs.rootfs, listOf("/bin/sh", "-lc", "sleep 30"), s.workspaceGuestPath("janux-device"), env, 1_500)
            stage("timeout.done code=" + timed.exitCode)
            assertTrue(timed.timedOut)
        } else {
            val timed = s.run("janux-device", listOf("/bin/sh", "-lc", "sleep 30"), null, 1_500) {}
            stage("timeout.done code=" + timed.exitCode)
            assertTrue("expected timeout: ${timed.output}", timed.timedOut)
        }
        stage("node.start")
        val node = s.run(
            "janux-device",
            listOf("/usr/bin/node", "-e", "process.stdout.write(process.version+'/'+process.versions.modules)"),
            null, 30_000,
        ) {}
        stage("node.done code=" + node.exitCode)
        assertEquals(node.output, 0, node.exitCode)
        assertTrue(node.output, node.output.contains("v${BuildConfig.NODE_DIST_VERSION}/${BuildConfig.NODE_ABI}"))
        Unit
    }

    @Test
    fun dshHomeStoreConfigAndRecovery() = runBlocking {
        requireReady()
        withRuntimeCopy { dirs, runtime ->
            val script = context.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            val register = context.assets.open(DshInstall.REGISTER_ASSET).use { it.readBytes() }
            val store = openDshHomeStoreForTest(dirs, runtime, script, register, "phase2-test")
            store.initializeProfile("web")
            val config = "/opt/deck-dsh-home/profiles/web/cordis.patch.yml"
            suspend fun rm(path: String) = runtime.run(
                dirs.rootfs, listOf("/bin/rm", "-rf", path), "/", GuestEnvironment.base(network = false), 20_000,
            )
            rm(config)
            assertTrue(store.readConfig("web") is DshConfigRead.Missing)
            val first = "- id: phase2\n  disabled: true\n"
            assertTrue(store.saveConfig("web", "missing", first, false).ok)
            val saved = store.readConfig("web") as DshConfigRead.Present
            assertEquals(first, saved.text)
            assertFalse(store.saveConfig("web", "missing", first, false).ok)
            val second = first + "- id: phase2-extra\n  disabled: true\n"
            assertTrue(store.saveConfig("web", saved.revision, second, true).ok)
            assertEquals(first, store.readPreviousConfig("web"))

            rm(config)
            runtime.writeFile(dirs.rootfs, config, ByteArray(0), 420, true)
            val empty = store.readConfig("web") as DshConfigRead.Empty
            assertTrue(store.saveConfig("web", empty.revision, "[]\n", true).ok)
            assertEquals("", store.readPreviousConfig("web"))
            runtime.writeFile(dirs.rootfs, config, "[".toByteArray(), 420, true)
            val corrupt = store.readConfig("web") as DshConfigRead.Present
            store.initializeProfile("web")
            assertEquals("[", (store.readConfig("web") as DshConfigRead.Present).text)
            assertTrue(store.saveConfig("web", corrupt.revision, "[]\n", false).ok)
            rm(config)
            assertEquals(0, runtime.run(
                dirs.rootfs, listOf("/bin/mkdir", "-p", config), "/", GuestEnvironment.base(network = false), 20_000,
            ).exitCode)
            assertTrue(store.readConfig("web") is DshConfigRead.Failed)
            store.initializeProfile("web")
            assertFalse(store.saveConfig("web", "missing", "[]\n", false).ok)
            rm(config)
            store.initializeProfile("web")
            assertTrue(store.readConfig("web") is DshConfigRead.Missing)
            assertTrue(store.saveConfig("web", "missing", first, false).ok)
            val existing = store.readConfig("web") as DshConfigRead.Present
            assertEquals(first, existing.text)
            store.initializeProfile("web")
            assertEquals(existing.revision, (store.readConfig("web") as DshConfigRead.Present).revision)

            // The host only prepares its profile. DSH manages the rest of the home directory.
            val userDir = "/opt/deck-dsh-home/skills/example"
            val document = "Managed by DSH".toByteArray()
            assertEquals(0, runtime.run(
                dirs.rootfs, listOf("/bin/mkdir", "-p", userDir), "/", GuestEnvironment.base(network = false), 20_000,
            ).exitCode)
            runtime.writeFile(dirs.rootfs, "$userDir/SKILL.md", document, 420, true)
            store.initializeProfile("web")
            assertArrayEquals(document, runtime.readFile(dirs.rootfs, "$userDir/SKILL.md"))

            runtime.writeFile(
                dirs.rootfs, "/opt/deck-dsh-home/deck-next-alarm.json",
                """{"nextAt":1234567890}""".toByteArray(), 420, true,
            )
            assertEquals(1234567890L, store.readAlarm())
            rm("/opt/deck-dsh-home/deck-next-alarm.json")
            assertNull(store.readAlarm())

            // A fresh profile in the isolated store gets the downloaded bundle before Web opens.
            rm("/opt/deck-dsh-home/profiles/web")
            store.initializeProfile("web")
            val selected = checkNotNull(HarnessRuntime(context).selection)
            store.ensureDefaultBundle(selected.root)
            val manifest = runtime.readFile(dirs.rootfs, "/opt/deck-dsh-home/profiles/web/package.json")
                ?: throw AssertionError("profile manifest missing")
            val manifestText = manifest.decodeToString()
            assertTrue(manifestText.contains("\"dsh-deck-bridge\""))
            val marker = runtime.readFile(
                dirs.rootfs, "/opt/deck-dsh-home/profiles/web/.deck-default-plugins/dsh-deck-bridge",
            )?.decodeToString().orEmpty()
            assertTrue(marker.contains("registry"))
            assertNotNull(runtime.readFile(
                dirs.rootfs, "/opt/deck-dsh-home/profiles/web/node_modules/dsh-deck-bridge/node_modules/dsh-cua-android/lib/index.js",
            ))
            assertTrue(store.readConfig("web") is DshConfigRead.Missing)
            assertTrue(store.saveConfig("web", "missing", first, false).ok)

            fun request(action: String, text: String = "", revision: String = ""): String =
                JSONObject().put("id", 1).put("action", action).put("text", text).put("revision", revision).toString()
            fun response(json: String): JSONObject = JSONObject(json)
            val readResponse = response(WebSettingsDocument.handle(store, context, JSONObject(request("read"))))
            assertTrue(readResponse.getBoolean("ok"))
            assertEquals(first, readResponse.getString("text"))
            val revision = readResponse.getString("revision")
            val invalid = response(WebSettingsDocument.handle(
                store, context, JSONObject(request("save", "[", revision)),
            ))
            assertFalse(invalid.getBoolean("ok"))
            assertTrue(invalid.getString("error").contains("YAML"))
            val stale = response(WebSettingsDocument.handle(
                store, context, JSONObject(request("save", first + "\n", "stale")),
            ))
            assertFalse(stale.getBoolean("ok"))
            assertEquals("changed", stale.getString("error"))
            val edited = first + "- id: phase2-extra\n  disabled: true\n"
            val savedResponse = response(WebSettingsDocument.handle(
                store, context, JSONObject(request("save", edited, revision)),
            ))
            assertTrue(savedResponse.getBoolean("ok"))
            assertEquals(edited, (store.readConfig("web") as DshConfigRead.Present).text)
            assertEquals(first, store.readPreviousConfig("web"))
            assertArrayEquals(edited.toByteArray(), WebSettingsDocument.export(store))
            assertEquals(first, WebSettingsDocument.previous(store))
            runtime.writeFile(dirs.rootfs, config, "[".toByteArray(), 420, true)
            val repaired = response(WebSettingsDocument.handle(
                store, context, JSONObject(request("save", "[]\n", (store.readConfig("web") as DshConfigRead.Present).revision)),
            ))
            assertTrue(repaired.getBoolean("ok"))
            assertEquals(first, store.readPreviousConfig("web"))
        }
    }

    @Test
    fun dshStoreMigrationPreservesTree() = runBlocking {
        requireReady()
        withRuntimeCopy { source, runtime ->
            val target = File(source.rootfs.parentFile, source.rootfs.name + ".new")
            copyStore(source.rootfs, target)
            val home = "/opt/deck-dsh-home"
            runtime.writeFile(source.rootfs, "$home/.hidden", "hidden-data".toByteArray(), 420, true)
            runtime.writeFile(source.rootfs, "$home/bin/tool.sh", "#!/bin/sh\necho tool\n".toByteArray(), 493, true)
            val large = ByteArray(4 * 1024 * 1024 + 123) { (it % 251).toByte() }
            runtime.writeFile(source.rootfs, "$home/attachments/large.bin", large, 420, true)
            assertEquals(0, runtime.run(
                source.rootfs,
                listOf("/bin/sh", "-c", "mkdir -p \"$home/links\" && ln -s ../.hidden \"$home/links/hidden-link\""),
                "/", GuestEnvironment.base(network = false), 20_000,
            ).exitCode)
            assertEquals(0, runtime.run(
                target, listOf("/bin/rm", "-rf", home), "/", GuestEnvironment.base(network = false), 30_000,
            ).exitCode)
            val script = context.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            DshStoreMigrator(runtime, script).migrate(source.rootfs, target)
            assertArrayEquals("hidden-data".toByteArray(), runtime.readFile(target, "$home/.hidden"))
            assertEquals("hidden-data", runtime.readFile(target, "$home/.hidden")!!.decodeToString())
            assertArrayEquals(large, runtime.readFile(target, "$home/attachments/large.bin"))
            val link = runtime.run(
                target,
                listOf("/usr/bin/node", "-e", "console.log(require('node:fs').readlinkSync('$home/links/hidden-link'))"),
                "/", GuestEnvironment.base(network = false), 20_000,
            )
            assertEquals(0, link.exitCode)
            assertEquals("../.hidden", link.output.decodeToString().replace("\r", "").trim())
            val executable = runtime.run(
                target,
                listOf("/usr/bin/node", "-e", "require('node:fs').accessSync('$home/bin/tool.sh', require('node:fs').constants.X_OK)"),
                "/", GuestEnvironment.base(network = false), 20_000,
            )
            assertEquals(0, executable.exitCode)
            val sourceLarge = runtime.readFile(source.rootfs, "$home/attachments/large.bin")
            assertArrayEquals(large, sourceLarge)
        }
    }

    @Test
    fun oldMirrorIsNotImportedOrDeleted() = runBlocking {
        requireReady()
        val name = "phase2-backflow-${UUID.randomUUID()}.txt"
        val mirror = File(File(context.noBackupFilesDir, "dsh-host"), name)
        mirror.parentFile!!.mkdirs()
        mirror.writeText("mirror-only")
        try {
            WebShellHostKeeper.stopAndWait(context, CloseReason.Replace)
            WebShellHostKeeper.ensureStarted(context)
            var failed: HostState.Failed? = null
            for (attempt in 0 until 300) {
                when (val state = WebShellHostKeeper.state.value) {
                    is HostState.Ready -> break
                    is HostState.Failed -> { failed = state; break }
                    else -> Unit
                }
                delay(100)
            }
            check(failed == null) { "Web host failed: ${failed?.detail}" }
            WebShellHostKeeper.stopAndWait(context, CloseReason.Quit)
            assertNull(
                "old mirror file was imported into the store",
                SharedGuestRuntime.readFile(SandboxDirs(context).rootfs, "/opt/deck-dsh-home/$name"),
            )
            assertTrue("old mirror file was deleted", mirror.isFile)
            assertEquals("mirror-only", mirror.readText())
        } finally {
            WebShellHostKeeper.stopAndWait(context, CloseReason.Quit)
            mirror.delete()
        }
    }

    @Test
    fun activeTaskBlocksSettingsSaveWithoutStoppingHost() = runBlocking {
        requireReady()
        withIsolatedStore { store ->
            val before = prepareWebConfig(store)
            val draft = before.text + "# active-task-probe\n"
            val host = startWebHost()
            val app = context.applicationContext as DeckApp
            try {
                fun request() = JSONObject()
                    .put("id", 1).put("action", "save")
                    .put("revision", before.revision).put("text", draft)

                app.taskState._busy.value = true
                try {
                    val response = JSONObject(WebSettingsDocument.handle(store, context, request()))
                    assertFalse(response.getBoolean("ok"))
                    assertTrue(response.getString("error").contains("正在执行任务"))
                    assertEquals(before.text, (store.readConfig("web") as DshConfigRead.Present).text)
                    assertEquals(host, WebShellHostKeeper.state.value)
                } finally {
                    app.taskState._busy.value = false
                }

                app.taskState._activeConversations.value = listOf("phase2-active")
                try {
                    val response = JSONObject(WebSettingsDocument.handle(store, context, request()))
                    assertFalse(response.getBoolean("ok"))
                    assertTrue(response.getString("error").contains("正在执行任务"))
                    assertEquals(before.text, (store.readConfig("web") as DshConfigRead.Present).text)
                    assertEquals(host, WebShellHostKeeper.state.value)
                } finally {
                    app.taskState._activeConversations.value = emptyList()
                }
            } finally {
                WebShellHostKeeper.stopAndWait(context, CloseReason.Quit)
            }
        }
    }

    @Test
    fun settingsSaveWithRunningHostRestartsHostAfterWrite() = runBlocking {
        requireReady()
        withIsolatedStore { store ->
            val before = prepareWebConfig(store)
            val draft = before.text.trimEnd() + "\n- id: phase2-host-coord\n  disabled: true\n"
            val host = startWebHost()
            try {
                val response = JSONObject(WebSettingsDocument.handle(
                    store, context,
                    JSONObject().put("id", 1).put("action", "save")
                        .put("revision", before.revision).put("text", draft),
                ))
                assertTrue(response.getBoolean("ok"))
                assertEquals(draft, (store.readConfig("web") as DshConfigRead.Present).text)
                assertEquals(before.text, store.readPreviousConfig("web"))
                val restarted = awaitWebHostReady()
                assertTrue("host did not restart", restarted.startedAtMs > host.startedAtMs)
            } finally {
                WebShellHostKeeper.stopAndWait(context, CloseReason.Quit)
            }
        }
    }

    @Test
    fun alarmProjectionReloadsAfterAddChangeDeleteAndTimeBroadcast() = runBlocking {
        requireReady()
        val base = SandboxDirs(context)
        val path = "/opt/deck-dsh-home/deck-next-alarm.json"
        val original = SharedGuestRuntime.readFile(base.rootfs, path)
        try {
            suspend fun writeAlarm(at: Long) {
                SharedGuestRuntime.writeFile(
                    base.rootfs, path, """{"nextAt":$at}""".toByteArray(), 420, true,
                )
            }
            writeAlarm(System.currentTimeMillis() + 120_000)
            HarnessAlarm.reload(context)
            assertTrue(HarnessAlarm.dueSoon(context, 130_000))
            assertFalse(HarnessAlarm.dueSoon(context, 30_000))

            writeAlarm(System.currentTimeMillis() + 600_000)
            HarnessAlarm.reload(context)
            assertFalse(HarnessAlarm.dueSoon(context, 130_000))
            assertTrue(HarnessAlarm.dueSoon(context, 610_000))

            SharedGuestRuntime.run(
                base.rootfs, listOf("/bin/rm", "-f", path), "/",
                GuestEnvironment.base(network = false), 20_000,
            )
            HarnessAlarm.reload(context)
            assertFalse(HarnessAlarm.dueSoon(context, 610_000))

            BootRestoreReceiver().onReceive(context, Intent(Intent.ACTION_TIME_CHANGED))
            delay(200)
        } finally {
            if (original != null) {
                SharedGuestRuntime.writeFile(base.rootfs, path, original, 420, true)
            } else {
                SharedGuestRuntime.run(
                    base.rootfs, listOf("/bin/rm", "-f", path), "/",
                    GuestEnvironment.base(network = false), 20_000,
                )
            }
            HarnessAlarm.reload(context)
        }
    }

    @Test
    fun webAndSdkHostsShareStoreWithoutInterference() = runBlocking {
        requireReady()
        val host = HarnessHost(context, AndroidSandbox(context, SandboxState.get(context)))
        val store = DshHomeStores.get(context)
        val before = store.readConfig("web")
        var sdk: HarnessHost.Process? = null
        var web: HarnessHost.Process? = null
        try {
            coroutineScope {
                val sdkJob = async {
                    host.open(
                        "c:harness-host", "/workspace", emptyMap(),
                        HarnessHost.Profile.Sdk, sharedWorkspaces = true,
                    )
                }
                val webJob = async {
                    host.open(
                        "c:harness-host", "/workspace", emptyMap(),
                        HarnessHost.Profile.Web, sharedWorkspaces = true,
                    )
                }
                sdk = sdkJob.await()
                web = webJob.await()
            }
            delay(1_500)
            assertTrue("SDK host exited", checkNotNull(sdk).isAlive())
            assertTrue("Web host exited", checkNotNull(web).isAlive())
            val rootfs = SandboxDirs(context).rootfs
            assertNotNull(
                "web profile manifest missing",
                SharedGuestRuntime.readFile(rootfs, "/opt/deck-dsh-home/profiles/web/package.json"),
            )
            assertEquals("web profile changed while SDK host was open", before, store.readConfig("web"))
        } finally {
            runCatching { web?.close() }
            runCatching { sdk?.close() }
        }
    }

    private suspend fun startWebHost(): HostState.Ready {
        WebShellHostKeeper.stopAndWait(context, CloseReason.Replace)
        WebShellHostKeeper.ensureStarted(context)
        return awaitWebHostReady()
    }

    private suspend fun awaitWebHostReady(): HostState.Ready = withTimeout(90_000) {
        while (true) {
            val state = WebShellHostKeeper.state.value
            if (state is HostState.Ready) return@withTimeout state
            if (state is HostState.Failed) throw AssertionError("Web host failed: ${state.detail}")
            delay(100)
        }
        @Suppress("UNREACHABLE_CODE")
        throw AssertionError("Web host did not become ready")
    }

    private suspend fun prepareWebConfig(store: DshHomeStore): DshConfigRead.Present {
        store.initializeProfile("web")
        val revision = when (val current = store.readConfig("web")) {
            DshConfigRead.Missing -> "missing"
            is DshConfigRead.Empty -> current.revision
            is DshConfigRead.Present -> current.revision
            is DshConfigRead.Failed -> error("Cannot read isolated profile")
        }
        val fixture = "- id: phase2-host-fixture\n  disabled: true\n"
        assertTrue(store.saveConfig("web", revision, fixture, false).ok)
        return store.readConfig("web") as DshConfigRead.Present
    }

    private suspend fun withIsolatedStore(block: suspend (DshHomeStore) -> Unit) {
        withRuntimeCopy { dirs, runtime ->
            val script = context.assets.open("harness/deck-store-fs.cjs").use { it.readBytes() }
            val register = context.assets.open(DshInstall.REGISTER_ASSET).use { it.readBytes() }
            block(openDshHomeStoreForTest(dirs, runtime, script, register, "phase2-test"))
        }
    }

    @Test
    fun dshInteractiveTerminalOpensWritesResizesAndExits() = runBlocking {
        requireReady()
        val selected = checkNotNull(HarnessRuntime(context).selection)
        val probe = """
            const { createRequire } = require('node:module')
            const fromRelease = createRequire('${selected.root}/package.json')
            const fromRunner = createRequire(fromRelease.resolve('@deepseek-ai/dsh-subprocess-local'))
            const pty = fromRunner('node-pty')
            const term = pty.spawn('/bin/sh', ['-c',
              'stty -echo; echo READY; read input; test -t 0 && test -t 1 || exit 4; stty size; echo PTY_"${'$'}input"'
            ], { cols: 80, rows: 24, cwd: '/tmp', env: { PATH: '/usr/bin:/bin' } })
            const timer = setTimeout(() => { term.kill(); process.exit(5) }, 15000)
            let data = '', sent = false
            term.onData(v => {
              data += v
              if (!sent && data.includes('READY')) {
                sent = true
                term.resize(99, 37)
                term.write('hello\r')
              }
            })
            term.onExit(({exitCode}) => {
              clearTimeout(timer)
              if (exitCode !== 0 || !/37 99\s+PTY_hello/.test(data)) process.exit(6)
              console.log('PTY_OK')
            })
        """.trimIndent()
        val result = sandbox.run("janux-device", listOf("/usr/bin/node", "-e", probe), null, 30_000) {}
        assertEquals(result.output, 0, result.exitCode)
        assertTrue(result.output, result.output.contains("PTY_OK"))
    }
}

/** Offline acceptance of a freshly installed runtime. No setup, migration or settings writes. */
@RunWith(AndroidJUnit4::class)
class InstalledRuntimeDeviceTest : DevRuntimeTest() {
    @Test
    fun installedDshConfigurations() = runBlocking {
        requireReady()
        val selected = checkNotNull(HarnessRuntime(context).selection)
        val cli = selected.root + "/node_modules/@deepseek-ai/dsh/lib/bin.js"
        val config = "/opt/deck-config"
        withRuntimeCopy { dirs, runtime ->
            val store = dirs.rootfs
            for (profile in HarnessHost.Profile.entries) {
                profile.forEachConfig(context, config) { name, bytes ->
                    runtime.writeFile(store, "$config/$name", bytes, 420, true)
                }
                val args = listOf("/usr/bin/node", cli, "--profile", profile.id,
                    "--patch", "$config/${profile.patch}", "--dump-config")
                val result = runtime.run(
                    store, args, selected.root, GuestEnvironment.base(network = false,
                        extra = mapOf("DSH_HOME" to selected.root + "/.check")), 90_000,
                )
                assertFalse("DSH $profile timed out", result.timedOut)
                assertEquals("DSH $profile", 0, result.exitCode)
                assertTrue("empty DSH $profile config", result.output.isNotEmpty())
            }
        }
    }

    @Test
    fun offlineToolVersions() = runBlocking {
        requireReady()
        val s = sandbox
        for ((args, marker) in listOf(
            listOf("git", "--version") to "git version ",
            listOf("gh", "--version") to "gh version ",
            listOf("rg", "--version") to "ripgrep ",
            listOf("python3", "-c", "import PIL, pypdf; print('PY_TOOLS_OK')") to "PY_TOOLS_OK",
            listOf("npm", "--version") to DshInstall.NPM_VERSION,
            listOf("pnpm", "--version") to pinnedPackage("pnpm"),
        )) {
            val result = s.run("janux-device", args, null, 60_000) {}
            assertEquals(args.first() + " " + result.output, 0, result.exitCode)
            assertTrue(result.output, result.output.contains(marker))
        }
    }

    @Test
    fun installedNpmExecLoadsWebWithoutWorkspaceSync(): Unit = runBlocking {
        requireReady()
        val selected = checkNotNull(HarnessRuntime(context).selection)
        val result = SharedGuestRuntime.run(SandboxDirs(context).rootfs,
            listOf("${selected.root}/bin/npm", "exec", "--offline", "--yes=false", "--", "dsh", "--profile", "web", "--dump-config"),
            selected.root, GuestEnvironment.base(
                home = selected.root + "/.home", network = false, extra = mapOf("DSH_HOME" to selected.root + "/.check")),
            90_000)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.isNotEmpty() && !result.timedOut)
    }

    /** Run after opening a fresh Web profile, before editing its plugin list. */
    @Test
    fun downloadedDeckBundleIsRegisteredInWeb(): Unit = runBlocking {
        requireReady()
        val selected = checkNotNull(HarnessRuntime(context).selection)
        val lock = context.assets.open(DshInstall.LOCK_ASSET).use { it.readBytes() }
        val installed = checkNotNull(SharedGuestRuntime.readFile(SandboxDirs(context).rootfs, "${selected.root}/package-lock.json"))
        val seed = DshInstall.installedBundle(installed, selected.identity.payloadSha256)
        val plan = DshInstall.plan(selected.identity.version, lock, BuildConfig.INSTALL_LOCK_SHA, seed)
        val audit = context.assets.open(DshInstall.REGISTER_ASSET).bufferedReader().use { it.readText() }
        val result = SharedGuestRuntime.run(
            SandboxDirs(context).rootfs,
            listOf("/usr/bin/node", "-e", audit, "audit-profile", plan.pins), selected.root,
            GuestEnvironment.base(network = false, extra = mapOf("DSH_HOME" to "/opt/deck-dsh-home")),
            30_000,
        )
        assertFalse(result.timedOut)
        assertEquals(0, result.exitCode)
        val marker = result.output.decodeToString().trim()
        assertEquals("DECK_BUNDLE_OK ${seed.release}", marker)
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply { putString("deckStage", marker) })
    }

    @Test
    fun dshKoffiAndTargetDirectoryArePresent() = runBlocking {
        requireReady()
        val s = sandbox
        val selected = checkNotNull(HarnessRuntime(context).selection)
        val node = s.run(
            "janux-device",
            listOf(
                "/usr/bin/node", "-e",
                "const {createRequire}=require('node:module'); const r=createRequire('${selected.root}/package.json');" +
                    "const koffi=r('koffi'); const dsh=r('${selected.root}/node_modules/@deepseek-ai/dsh/package.json');if(koffi.version!=='${pinnedPackage("koffi")}')process.exit(1);" +
                    "console.log('KOFFI_OK '+dsh.version+' '+process.version)",
            ),
            null, 60_000,
        ) {}
        assertEquals(node.output, 0, node.exitCode)
        assertTrue(node.output, node.output.contains("KOFFI_OK ${selected.identity.version} v${BuildConfig.NODE_DIST_VERSION}"))
        val target = s.run("janux-device", listOf("/bin/sh", "-lc", "test -d /etc/target && printf TARGET_OK"), null, 30_000) {}
        assertEquals(target.output, 0, target.exitCode)
        assertTrue(target.output, target.output.contains("TARGET_OK"))
    }
}
