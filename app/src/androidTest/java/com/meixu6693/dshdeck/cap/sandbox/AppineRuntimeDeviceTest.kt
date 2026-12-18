package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/** Device checks for the Appine single-APK runtime. Requires the installed debug/dev APK and no network. */
@RunWith(AndroidJUnit4::class)
class AppineRuntimeDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val sandbox get() = AndroidSandbox(context, SandboxState.get(context))

    @Test
    fun prepareDevRuntime() = runBlocking {
        assertEquals("com.meixu6693.dshdeck.dev", context.packageName)
        val current = sandbox.awaitReady(300_000)
        assertTrue("dev runtime initialization failed: $current", current is SandboxStatus.Ready)
        requireReady()
    }

    @Test
    fun installedDshConfigurations() = runBlocking {
        requireReady()
        val s = sandbox
        val selected = checkNotNull(com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection)
        val base = selected.root + "/node_modules/"
        val dirs = SandboxDirs(context)
        val config = "/opt/deck-config"
        for (name in listOf("deck-web.yml", "deck-sdk.yml", "deck-acp.yml", "deck-web-verify.yml",
                "android-session-publish.cjs", "deck-host-control.mjs", "deck-sandbox-context.mjs",
                "deck-runtime.mjs", "deck-settings-sessions.mjs", "ca-certificates.pem")) {
            val bytes = context.assets.open("harness/$name").bufferedReader().use { it.readText() }
                .replace("__DECK_CONFIG__", config).toByteArray()
            SharedAppineRuntime.writeFile(dirs.rootfs, "$config/$name", bytes, 420, true)
        }
        for (name in listOf("sdk", "web", "acp", "web-verify")) {
            val args = mutableListOf("/usr/bin/node", base + "@deepseek-ai/dsh/lib/bin.js", "--profile", name.removeSuffix("-verify"))
            args += listOf("--patch", "$config/deck-$name.yml", "--dump-config")
            val result = s.run("appine-device", args, null, 90_000) {}
            assertEquals("DSH $name " + result.output.take(180), 0, result.exitCode)
            assertTrue("empty DSH $name config", result.output.isNotBlank())
        }
    }

    private fun requireReady() {
        assertEquals("com.meixu6693.dshdeck.dev", context.packageName)
        assertTrue("runtime must be installed before this test: " + SandboxState.get(context).status.value,
            SandboxState.get(context).status.value is SandboxStatus.Ready)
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
        val native = com.meixu6693.dshdeck.core.sandbox.NativeAppineDriver
        val driver = object : com.meixu6693.dshdeck.core.sandbox.AppineDriver by native {
            override fun start(store: String, tier: Int, gpu: Boolean): Long {
                stage("start")
                return native.start(store, tier, gpu).also { stage("started") }
            }
            override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int {
                val original = argv.toList()
                val timeout = original.indexOf("/usr/bin/timeout")
                val duration = if (timeout < 0) "" else original[timeout+3]
                val mode = InstrumentationRegistry.getArguments().getString("timer") ?: "original"
                val args = if (duration == "2" && mode == "host")
                    (original.take(timeout) + original.drop(timeout+4)).toTypedArray() else argv
                stage("spawn.$duration.$mode")
                return native.spawn(machine, console, program, args, env).also { stage("spawn.done") }
            }
            override fun waitFor(machine: Long, pid: Int): Int {
                stage("wait")
                return native.waitFor(machine,pid).also { stage("wait.done.$it") }
            }
            override fun closeConsole(machine: Long, console: Int) {
                stage("close")
                native.closeConsole(machine,console)
                stage("close.done")
            }
            override fun stop(machine: Long) {
                stage("stop")
                native.stop(machine)
                stage("stop.done")
            }
        }
        val runtime = com.meixu6693.dshdeck.core.sandbox.AppineRuntime(driver)
        val env = com.meixu6693.dshdeck.core.sandbox.AppineEnvironment.base(network=false)
        val dirs = SandboxDirs(context)
        val variant = InstrumentationRegistry.getArguments().getString("timer")
        stage("exit7.start")
        val r = s.run(
            "appine-device",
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
            val timed = runtime.run(dirs.rootfs, listOf("/bin/sh", "-lc", "sleep 30"), s.workspaceGuestPath("appine-device"), env, 1_500)
            stage("timeout.done code=" + timed.exitCode)
            assertTrue(timed.timedOut)
        } else {
            val timed = s.run("appine-device", listOf("/bin/sh", "-lc", "sleep 30"), null, 1_500) {}
            stage("timeout.done code=" + timed.exitCode)
            assertTrue("expected timeout: ${timed.output}", timed.timedOut)
        }
        stage("node.start")
        val node = s.run(
            "appine-device",
            listOf("/usr/bin/node", "-e", "process.stdout.write(process.version+'/'+process.versions.modules)"),
            null, 30_000,
        ) {}
        stage("node.done code=" + node.exitCode)
        assertEquals(node.output, 0, node.exitCode)
        assertTrue(node.output, Regex("""\bv26\.\d+\.\d+/147\b""").containsMatchIn(node.output))
        Unit
    }

    @Test
    fun terminalLifecycleResizeAndExit() = runBlocking {
        requireReady()
        val shell = sandbox.openShell("appine-device", 80, 24)
        val seen = StringBuilder()
        val reader = thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(2048)
                while (true) {
                    val n = shell.output.read(buf)
                    if (n < 0) break
                    synchronized(seen) { seen.append(String(buf, 0, n)) }
                }
            }
        }
        try {
            shell.input.write("printf 'TERM_%s\\n' OK\n".toByteArray())
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                if (synchronized(seen) { seen.toString() }.contains("TERM_OK")) break
                Thread.sleep(50)
            }
            assertTrue("terminal output: $seen", synchronized(seen) { seen.toString() }.contains("TERM_OK"))
            shell.resize(100, 30)
            shell.input.write("printf 'TERM_%s\\n' TWO\n".toByteArray())
            val deadline2 = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline2) {
                if (synchronized(seen) { seen.toString() }.contains("TERM_TWO")) break
                Thread.sleep(50)
            }
            assertTrue("terminal output after resize: $seen", synchronized(seen) { seen.toString() }.contains("TERM_TWO"))
            shell.input.write("exit 3\n".toByteArray())
            val code = withTimeout(20_000) { shell.exited.await() }
            assertEquals(3, code)
        } finally {
            shell.close()
            reader.join(2_000)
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
            listOf("npm", "--version") to "11.21.3",
            listOf("pnpm", "--version") to "11.29.0",
        )) {
            val result = s.run("appine-device", args, null, 60_000) {}
            assertEquals(args.first() + " " + result.output, 0, result.exitCode)
            assertTrue(result.output, result.output.contains(marker))
        }
    }

    @Test
    fun installedNpmExecLoadsWebWithoutWorkspaceSync(): Unit = runBlocking {
        requireReady()
        val selected = checkNotNull(com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection)
        val result = SharedAppineRuntime.run(SandboxDirs(context).rootfs,
            listOf("${selected.root}/bin/npm", "exec", "--offline", "--yes=false", "--", "dsh", "--profile", "web", "--dump-config"),
            selected.root, com.meixu6693.dshdeck.core.sandbox.AppineEnvironment.base(
                home = selected.root + "/.home", network = false, extra = mapOf("DSH_HOME" to selected.root + "/.check")),
            90_000)
        assertEquals(0, result.exitCode)
        assertTrue(result.output.isNotEmpty() && !result.timedOut)
    }

    /** Run after opening a fresh Web profile, before editing its plugin list. */
    @Test
    fun downloadedDeckBundleIsRegisteredInWeb(): Unit = runBlocking {
        requireReady()
        val selected = checkNotNull(com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection)
        val js = """
            const fs = require('node:fs')
            const profile = '/opt/deck-dsh-home/profiles/web'
            const name = 'dsh-deck-bridge'
            const manifest = require(profile + '/package.json')
            if (manifest.dsh.profile.bundles.filter(x => x === name).length !== 1) process.exit(51)
            const spec = manifest.dependencies?.[name]
            if (typeof spec !== 'string' || /^(file|link):/.test(spec)) process.exit(55)
            if (fs.existsSync('./node_modules/' + name)) process.exit(56)
            if (!fs.readFileSync(profile + '/.deck-default-plugins/' + name, 'utf8').split(/\r?\n/).includes('registry')) process.exit(57)
            const path = profile + '/node_modules/' + name
            const bundle = require(path + '/package.json')
            if (bundle.name !== name || !bundle.version) process.exit(52)
            if (fs.readFileSync(profile + '/.deck-default-plugins/' + name, 'utf8').split('\n')[0] !== bundle.version) process.exit(53)
            fs.accessSync(path + '/cordis.patch.yml')
            const versions = [bundle.version]
            for (const id of ['dsh-deck-touch', 'dsh-deck-phone']) {
                const child = require(path + '/node_modules/' + id + '/package.json')
                if (child.name !== id || !child.version) process.exit(54)
                versions.push(child.version)
            }
            console.log('DECK_BUNDLE_OK ' + versions.join(' '))
        """.trimIndent()
        val result = SharedAppineRuntime.run(SandboxDirs(context).rootfs,
            listOf("/usr/bin/node", "-e", js), selected.root,
            com.meixu6693.dshdeck.core.sandbox.AppineEnvironment.base(network = false), 30_000)
        assertEquals(0, result.exitCode)
        val marker = result.output.decodeToString().trim()
        assertTrue(marker.matches(Regex("""DECK_BUNDLE_OK( [0-9A-Za-z.+-]+){3}""")))
        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply { putString("deckStage", marker) })
    }

    @Test
    fun dshInteractiveTerminalOpensWritesResizesAndExits() = runBlocking {
        requireReady()
        val selected = checkNotNull(com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection)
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
        val result = sandbox.run("appine-device", listOf("/usr/bin/node", "-e", probe), null, 30_000) {}
        assertEquals(result.output, 0, result.exitCode)
        assertTrue(result.output, result.output.contains("PTY_OK"))
    }

    @Test
    fun dshKoffiAndTargetDirectoryArePresent() = runBlocking {
        requireReady()
        val s = sandbox
        val selected = checkNotNull(com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection)
        val node = s.run(
            "appine-device",
            listOf(
                "/usr/bin/node", "-e",
                "const {createRequire}=require('node:module'); const r=createRequire('${selected.root}/package.json');" +
                    "const koffi=r('koffi'); const dsh=r('${selected.root}/node_modules/@deepseek-ai/dsh/package.json');if(koffi.version!=='3.1.3')process.exit(1);" +
                    "console.log('KOFFI_OK '+dsh.version+' '+process.version)",
            ),
            null, 60_000,
        ) {}
        assertEquals(node.output, 0, node.exitCode)
        assertTrue(node.output, node.output.contains("KOFFI_OK ${selected.identity.version} v26."))
        val target = s.run("appine-device", listOf("/bin/sh", "-lc", "test -d /etc/target && printf TARGET_OK"), null, 30_000) {}
        assertEquals(target.output, 0, target.exitCode)
        assertTrue(target.output, target.output.contains("TARGET_OK"))
    }
}
