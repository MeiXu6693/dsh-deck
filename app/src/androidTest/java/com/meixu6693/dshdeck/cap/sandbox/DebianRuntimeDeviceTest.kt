package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.util.Log
import java.security.MessageDigest
import com.meixu6693.dshdeck.cap.sandbox.SharedAppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.HarnessNpmInstaller
import com.meixu6693.dshdeck.harness.HarnessRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Debian 13 glibc device checks; run only against com.meixu6693.dshdeck.dev.d104. */
@RunWith(AndroidJUnit4::class)
open class DebianRuntimeDeviceTest : AppineRuntimeDeviceTest() {
    override val expectedPackage: String get() = "com.meixu6693.dshdeck.dev.d104"
    private val target: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun readySandbox(): AndroidSandbox {
        assertEquals(expectedPackage, target.packageName)
        val status = SandboxState.get(target).status.value
        assertTrue("runtime must be installed before this test: $status", status is SandboxStatus.Ready)
        return AndroidSandbox(target, SandboxState.get(target))
    }

    @Test
    fun debianIdentityToolsAndBwrapIsolation(): Unit = runBlocking {
        val sandbox = readySandbox()
        val identity = """
            set -eu
            grep -E '^(ID|VERSION_ID|VERSION_CODENAME)=' /etc/os-release
            getconf GNU_LIBC_VERSION
            uname -m
            /usr/bin/node -p 'JSON.stringify({version:process.version,arch:process.arch,modules:process.versions.modules,glibc:process.report.getReport().header.glibcVersionRuntime})'
            test -d /etc/target && test -d /opt/deck-dsh-home && test -d /workspace
            test ! -e /sdcard && test ! -e /data/user/0
            echo ISOLATION_OK
        """.trimIndent()
        val id = sandbox.run("debian-device", listOf("/bin/sh", "-c", identity), null, 60_000) {}
        assertEquals(id.output, 0, id.exitCode)
        assertTrue(id.output, id.output.contains("ID=debian"))
        assertTrue(id.output, id.output.contains("VERSION_ID=\"13\""))
        assertTrue(id.output, id.output.contains("VERSION_CODENAME=trixie"))
        assertTrue(id.output, Regex("""glibc 2\.[0-9.]+""").containsMatchIn(id.output))
        assertTrue(id.output, id.output.contains("aarch64"))
        assertTrue(id.output, id.output.contains("\"version\":\"v26.15.0\""))
        assertTrue(id.output, id.output.contains("\"arch\":\"arm64\""))
        assertTrue(id.output, id.output.contains("\"modules\":\"147\""))
        assertTrue(id.output, Regex(""""glibc":"2\.[0-9.]+"""").containsMatchIn(id.output))
        assertTrue(id.output, id.output.contains("ISOLATION_OK"))
        Log.i("DebianLab", "IDENTITY " + id.output.replace("\r", "").replace("\n", " | "))

        for ((args, marker) in listOf(
            listOf("/bin/bash", "--version") to "GNU bash",
            listOf("/usr/bin/git", "--version") to "git version",
            listOf("/usr/bin/gh", "--version") to "gh version",
            listOf("/usr/bin/rg", "--version") to "ripgrep ",
            listOf("/usr/bin/python3", "-c", "import PIL, pypdf; print('PY_TOOLS_OK')") to "PY_TOOLS_OK",
            listOf("/usr/bin/tar", "--version") to "tar (GNU tar)",
            listOf("/usr/bin/timeout", "--version") to "GNU coreutils",
            listOf("/usr/bin/curl", "--version") to "curl ",
            listOf("/usr/bin/jq", "--version") to "jq-",
        )) {
            val result = sandbox.run("debian-device", args, null, 60_000) {}
            assertEquals(args.joinToString(" ") + " -> " + result.output, 0, result.exitCode)
            assertTrue(args.joinToString(" ") + " missing $marker: " + result.output, result.output.contains(marker))
        }
        val bwrap = sandbox.run(
            "debian-device",
            listOf(
                "/usr/bin/node", "-e",
                "const {spawnSync}=require('node:child_process');" +
                    "const args=['--ro-bind','/','/','--dev','/dev','--unshare-pid','--proc','/proc','--die-with-parent','--','true'];" +
                    "const r=spawnSync('bwrap',args,{timeout:5000,encoding:'utf8'});" +
                    "console.log('BWRAP_PROBE '+JSON.stringify({status:r.status,error:r.error&&r.error.code}));" +
                    "process.exit(r.status===0?0:1)",
            ),
            null, 30_000,
        ) {}
        assertEquals(bwrap.output, 0, bwrap.exitCode)
        assertTrue(bwrap.output, bwrap.output.contains("\"status\":0"))
        assertFalse(bwrap.output, bwrap.output.contains("musl_arm64/koffi.node"))
        Log.i("DebianLab", "BWRAP " + bwrap.output.trim())
    }

    @Test
    fun koffiIsGlibcAndNodePtyPrebuildExists(): Unit = runBlocking {
        val sandbox = readySandbox()
        val selected = checkNotNull(HarnessRuntime(target).selection)
        val script = """
            const fs = require('node:fs')
            const path = require('node:path')
            const { createRequire } = require('node:module')
            const root = createRequire('${selected.root}/package.json')
            const k = root('koffi')
            const koffiNodes = Object.keys(require.cache).filter(p => p.endsWith('/koffi.node'))
            const sub = createRequire(root.resolve('@deepseek-ai/dsh-subprocess-local'))
            const pty = path.dirname(sub.resolve('node-pty/package.json'))
            const ptyNode = path.join(pty, 'prebuilds', 'linux-arm64', 'pty.node')
            const header = fs.existsSync(ptyNode) ? fs.readFileSync(ptyNode).subarray(0, 4).toString('latin1') : ''
            console.log(JSON.stringify({
              koffi: k.version,
              koffiNodes,
              ptyVersion: JSON.parse(fs.readFileSync(path.join(pty, 'package.json'), 'utf8')).version,
              ptyNode,
              ptyElf: header === '\x7fELF',
              ptyMuslDir: fs.existsSync(path.join(pty, 'prebuilds', 'linux-arm64-musl')),
              node: process.version,
              abi: process.versions.modules,
              glibc: process.report.getReport().header.glibcVersionRuntime
            }))
        """.trimIndent()
        val result = sandbox.run("debian-device", listOf("/usr/bin/node", "-e", script), null, 60_000) {}
        assertEquals(result.output, 0, result.exitCode)
        assertTrue(result.output, result.output.contains("\"koffi\":\"3.1.3\""))
        assertTrue(result.output, result.output.contains("/linux_arm64/koffi.node"))
        assertFalse(result.output, result.output.contains("/musl_arm64/koffi.node"))
        assertTrue(result.output, result.output.contains("\"ptyElf\":true"))
        assertTrue(result.output, result.output.contains("\"ptyMuslDir\":false"))
        assertTrue(result.output, result.output.contains("\"node\":\"v26.15.0\""))
        assertTrue(result.output, result.output.contains("\"abi\":\"147\""))
        Log.i("DebianLab", "KOFFI_PTY " + result.output.trim())
    }

    @Test
    fun koffiReadsGlibcVersion(): Unit = runBlocking {
        val selected = checkNotNull(HarnessRuntime(target).selection)
        val env = AppineEnvironment.base(
            home = selected.root + "/.home", network = false,
            extra = mapOf("DSH_HOME" to selected.root + "/.check"),
        )
        val script = """
            const { createRequire } = require('node:module')
            const root = createRequire('${selected.root}/package.json')
            const koffi = root('koffi')
            const libc = koffi.load('libc.so.6')
            const version = libc.func('const char *gnu_get_libc_version(void)')
            console.log(JSON.stringify({
              koffi: koffi.version,
              glibc: version(),
              nodes: Object.keys(require.cache).filter(p => p.endsWith('/koffi.node'))
            }))
        """.trimIndent()
        val result = SharedAppineRuntime.run(
            SandboxDirs(target).rootfs, listOf("/usr/bin/node", "-e", script),
            selected.root, env, 60_000,
        )
        assertEquals(result.output.decodeToString(), 0, result.exitCode)
        val text = result.output.decodeToString().replace("\r", "")
        assertTrue(text, text.contains("\"koffi\":\"3.1.3\""))
        assertTrue(text, Regex(""""glibc":"2\.[0-9.]+"""").containsMatchIn(text))
        assertTrue(text, text.contains("/linux_arm64/koffi.node"))
        assertFalse(text, text.contains("/musl_arm64/koffi.node"))
        Log.i("DebianLab", "KOFFI_GLIBC " + text.trim())
    }

    @Test
    fun profilePluginFilesAndVersions(): Unit = runBlocking {
        val selected = checkNotNull(HarnessRuntime(target).selection)
        val store = SandboxDirs(target).rootfs
        val paths = listOf(
            "/opt/deck-dsh-home/profiles/web/package.json",
            "/opt/deck-dsh-home/profiles/web/pnpm-lock.yaml",
            "/opt/deck-dsh-home/profiles/web/cordis.patch.yml",
            "/opt/deck-dsh-home/profiles/web/.deck-default-plugins/dsh-deck-bridge",
        )
        val sha = MessageDigest.getInstance("SHA-256")
        for (path in paths) {
            val bytes = SharedAppineRuntime.readFile(store, path)
            val digest = if (bytes != null) MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) } else "missing"
            Log.i("DebianLab", "PROFILE_FILE $path bytes=${bytes?.size} sha256=$digest")
            if (path.endsWith("package.json") && bytes != null) {
                Log.i("DebianLab", "PROFILE_PACKAGE " + bytes.decodeToString().replace("\n", " "))
            }
            if (path.endsWith("cordis.patch.yml") && bytes != null) {
                Log.i("DebianLab", "PROFILE_PATCH " + bytes.decodeToString().replace("\n", " "))
            }
        }
        val env = AppineEnvironment.base(
            home = selected.root + "/.home", network = false,
            extra = mapOf("DSH_HOME" to selected.root + "/.check"),
        )
        val script = """
            const fs = require('node:fs')
            const path = require('node:path')
            const base = '/opt/deck-dsh-home/profiles/web'
            const manifest = JSON.parse(fs.readFileSync(path.join(base, 'package.json'), 'utf8'))
            const out = { dependencies: manifest.dependencies || {}, bundles: manifest.dsh?.profile?.bundles || [] }
            for (const pkg of [
              '@deepseek-ai/dsh-experimental-terminal-bundle',
              '@deepseek-ai/dsh-experimental-speech-to-text-sensevoice',
              '@deepseek-ai/dsh-experimental-speech-to-text',
              '@deepseek-ai/dsh-experimental-voice-input-bundle'
            ]) {
              const file = path.join(base, 'node_modules', pkg, 'package.json')
              out[pkg] = fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')).version : null
            }
            const lock = path.join(base, 'pnpm-lock.yaml')
            out.lockBytes = fs.existsSync(lock) ? fs.statSync(lock).size : null
            console.log(JSON.stringify(out))
        """.trimIndent()
        val result = SharedAppineRuntime.run(
            store, listOf("/usr/bin/node", "-e", script),
            selected.root, env, 60_000,
        )
        assertEquals(result.output.decodeToString(), 0, result.exitCode)
        Log.i("DebianLab", "PROFILE_PLUGINS " + result.output.decodeToString().replace("\r", "").trim())
    }

    @Test
    fun dshCtxSubprocessSuccessAndNonZero(): Unit = runBlocking {
        val selected = checkNotNull(HarnessRuntime(target).selection)
        val env = AppineEnvironment.base(
            home = selected.root + "/.home", network = false,
            extra = mapOf("DSH_HOME" to selected.root + "/.check"),
        )
        val script = """
            import { Context } from '@deepseek-ai/cordis'
            import LocalSubprocessRuntime from '@deepseek-ai/dsh-subprocess-local'
            const root = new Context()
            await root.plugin(LocalSubprocessRuntime)
            const sub = root.subprocess
            async function run(argv) {
              const exe = await sub.resolveExecutable(argv[0])
              const h = sub.spawn({
                argv: [exe, ...argv.slice(1)],
                cwd: '${selected.root}',
                stdio: { stdin: 'ignore', stdout: { maxBytes: 65536 }, stderr: { maxBytes: 65536 } },
                graceMs: 5000,
              })
              const outcome = await h.done
              const out = h.collected.stdout?.readFrom(0).text || ''
              const err = h.collected.stderr?.readFrom(0).text || ''
              await h.waitForExit()
              return { outcome, out, err }
            }
            const ok = await run(['/bin/sh', '-c', 'printf SUBPROCESS_OK'])
            const bad = await run(['/bin/sh', '-c', 'printf SUBPROCESS_BAD >&2; exit 7'])
            console.log(JSON.stringify({ ok, bad, hasSpawn: typeof sub.spawn === 'function' }))
            await root.fiber.dispose()
        """.trimIndent()
        val result = SharedAppineRuntime.run(
            SandboxDirs(target).rootfs,
            listOf("/usr/bin/node", "--input-type=module", "-e", script),
            selected.root, env, 90_000,
        )
        assertEquals(result.output.decodeToString(), 0, result.exitCode)
        val text = result.output.decodeToString().replace("\r", "")
        assertTrue(text, text.contains("\"out\":\"SUBPROCESS_OK\""))
        assertTrue(text, text.contains("\"exitCode\":7"))
        assertTrue(text, text.contains("SUBPROCESS_BAD"))
        assertTrue(text, text.contains("\"hasSpawn\":true"))
        Log.i("DebianLab", "CTX_SUBPROCESS " + text.trim())
    }
}
