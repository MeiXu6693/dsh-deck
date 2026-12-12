package com.meixu6693.dshdeck.cap.sandbox

import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 启动器 deckrun 的真机用例:退出码、超时、断网、清场(脱离父进程的后代、Deck 被杀)。
 * 根文件系统与 SandboxSmokeTest 共用。
 */
@RunWith(AndroidJUnit4::class)
class DeckrunDeviceTest {

    @Test
    fun exitCodePassesThrough() {
        val r = run(launcher("--timeout", "30") + alpine("/bin/sh", "-c", "exit 7"))
        assertEquals(r.output, 7, r.exitCode)
    }

    @Test
    fun timeoutReturns124() {
        val r = run(launcher("--timeout", "2") + alpine("/bin/sleep", "30"))
        assertEquals(r.output, 124, r.exitCode)
        assertTrue("took ${r.elapsedMs} ms", r.elapsedMs < 5_000)
    }

    @Test
    fun detachedChildrenAreKilled() {
        val marker = "1001"
        val script = "setsid sleep $marker & (sleep $marker &) ; sleep $marker"
        val r = run(launcher("--timeout", "2") + alpine("/bin/sh", "-c", script))
        assertEquals(r.output, 124, r.exitCode)
        assertEquals("leftover sleep processes", emptyList<Int>(), awaitGone(marker, 1_000))
    }

    @Test
    fun parentDeathKillsWholeTree() {
        val marker = "1002"
        val inner = (launcher("--timeout", "600") + alpine("/bin/sleep", marker)).joinToString(" ") { shQuote(it) }
        // 「假父进程」:先报自己的 PID,再在后台起启动器并等它
        val p = start(listOf("/system/bin/sh", "-c", "echo \$\$; $inner & wait"))
        try {
            val fakeParent = p.inputStream.bufferedReader().readLine().trim().toInt()
            val deadline = System.currentTimeMillis() + 15_000
            while (findProcesses(marker).isEmpty()) {
                if (System.currentTimeMillis() > deadline) fail("sandboxed sleep never started")
                Thread.sleep(100)
            }
            Os.kill(fakeParent, OsConstants.SIGKILL)
            assertEquals("leftover sleep processes", emptyList<Int>(), awaitGone(marker, 3_000))
        } finally {
            p.destroyForcibly()
        }
    }

    @Test
    fun kill9DeckrunLeavesNoSleep() {
        val marker = "1003"
        val script = "setsid sleep $marker & sleep $marker"
        val p = start(launcher("--timeout", "600") + alpine("/bin/sh", "-c", script))
        try {
            val deadline = System.currentTimeMillis() + 15_000
            while (findProcesses(marker).size < 2) {
                if (System.currentTimeMillis() > deadline) fail("sandboxed sleeps never started")
                Thread.sleep(100)
            }
            val launcherPid = File("/proc").listFiles().orEmpty().mapNotNull { it.name.toIntOrNull() }.single {
                val args = cmdline(it)
                args.firstOrNull()?.endsWith("libdeckrun.so") == true && script in args
            }
            // 启动器来不及清场:靠 PRoot 的 PDEATHSIG 与 PTRACE_O_EXITKILL 带走全部沙箱进程
            Os.kill(launcherPid, OsConstants.SIGKILL)
            assertEquals("leftover sleep processes", emptyList<Int>(), awaitGone(marker, 3_000))
        } finally {
            p.destroyForcibly()
        }
    }

    @Test
    fun netOffBlocksTcp() {
        val r = run(launcher("--timeout", "20", "--net", "off") + alpine("/bin/busybox", "nc", "-w", "2", "1.1.1.1", "80"))
        assertNotEquals(r.output, 0, r.exitCode)
        assertTrue(r.output, r.output.contains("Permission denied"))
    }

    @Test
    fun netOffAllowsLocalBridgeOnlyWhenEnabled() {
        val script = "import socket; a,b=socket.socketpair(); a.send(b'hello-unix'); print(b.recv(16).decode())"
        val command = launcher("--timeout", "20", "--net", "off") + alpine("/usr/bin/python3", "-c", script)
        val bridge = run(command, bridge = true)
        assertEquals(bridge.output, 0, bridge.exitCode)
        assertTrue(bridge.output, bridge.output.contains("hello-unix"))
    }

    @Test
    fun netOnAllowsTcp() {
        // 有的网络让 TCP 连上却不回应答:先在沙箱外挑一个真能拿到 HTTP 回复的地址,再让沙箱里连同一个
        val host = HTTP_PROBES.firstOrNull(::hostAnswersHttp)
        assumeTrue("no probe host answers HTTP on this network", host != null)
        // busybox nc 读到标准输入结束就退出,不等回应:发完请求后让输入再开 3 秒,慢一点的服务器也来得及回
        val script = "(printf 'HEAD / HTTP/1.0\\r\\n\\r\\n'; sleep 3) | nc -w 3 $host 80"
        val r = run(launcher("--timeout", "20", "--net", "on") + alpine("/bin/sh", "-c", script))
        assertTrue(r.output, r.output.contains("HTTP/"))
    }

    @Test
    fun oomScoreRaised() {
        val r = run(launcher("--timeout", "20") + alpine("/bin/cat", "/proc/self/oom_score_adj"))
        assertEquals(r.output, 0, r.exitCode)
        assertEquals("1000", r.output.trim())
    }

    @Test
    fun selfTestReportsSeccomp() {
        val r = run(listOf(SandboxSmokeTest.lib("libdeckrun.so"), "--self-test"))
        assertEquals(r.output, 0, r.exitCode)
        assertEquals(listOf("deckrun ok", "seccomp ok", "pty ok"), r.output.trim().lines())
    }

    @Test
    fun prootWithoutLoaderIsRefused() {
        val r = run(launcher("--timeout", "20") + SandboxSmokeTest.lib("libproot.so"))
        assertEquals(r.output, 125, r.exitCode)
        assertTrue(r.output, r.output.trim().lines().last().startsWith("deckrun: PROOT_LOADER missing"))
    }

    private data class Result(val exitCode: Int, val output: String, val elapsedMs: Long)

    private fun launcher(vararg options: String): List<String> =
        listOf(SandboxSmokeTest.lib("libdeckrun.so")) + options + "--"

    private fun alpine(vararg command: String): List<String> =
        SandboxSmokeTest.alpineCommand(*command).dropWhile { it != "--" }.drop(1)

    private fun start(cmd: List<String>, bridge: Boolean = false): Process {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment().apply {
            clear()
            putAll(ProcRunner.env(SandboxSmokeTest.testDirs, null, null, "smoke", harness = bridge))
        }
        return pb.start()
    }

    private fun run(cmd: List<String>, bridge: Boolean = false): Result {
        val begin = System.nanoTime()
        val p = start(cmd, bridge)
        var out = ""
        val reader = thread { out = p.inputStream.bufferedReader().readText() }
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            fail("command timed out: $cmd")
        }
        val elapsedMs = (System.nanoTime() - begin) / 1_000_000
        reader.join()
        Log.i(TAG, "exit=${p.exitValue()} ${elapsedMs}ms cmd=$cmd output=$out")
        return Result(p.exitValue(), out, elapsedMs)
    }

    /** 本 App 身份能看到的、命令行参数里有一项恰好等于 marker 的进程。 */
    private fun findProcesses(marker: String): List<Int> =
        File("/proc").listFiles().orEmpty().mapNotNull { dir ->
            dir.name.toIntOrNull()?.takeIf { cmdline(it).contains(marker) }
        }

    private fun cmdline(pid: Int): List<String> =
        runCatching { String(File("/proc/$pid/cmdline").readBytes(), Charsets.UTF_8).split('\u0000') }
            .getOrDefault(emptyList())

    private fun awaitGone(marker: String, withinMs: Long): List<Int> {
        val deadline = System.currentTimeMillis() + withinMs
        while (true) {
            val left = findProcesses(marker)
            if (left.isEmpty() || System.currentTimeMillis() > deadline) return left
            Thread.sleep(100)
        }
    }

    /** 沙箱外直接发一个 HEAD,拿到「HTTP/」开头的回复才算这个地址可用。 */
    private fun hostAnswersHttp(host: String): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, 80), 3_000)
            socket.soTimeout = 3_000
            socket.getOutputStream().write("HEAD / HTTP/1.0\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine()?.startsWith("HTTP/") == true
        }
    }.getOrDefault(false)

    private fun shQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    companion object {
        private const val TAG = "DeckrunDeviceTest"
        /** 按 IP 直连(沙箱里不依赖 DNS)的公共 HTTP 端点,各地网络通的不一样,挑第一个答得上的。 */
        private val HTTP_PROBES = listOf("1.1.1.1", "223.5.5.5", "1.0.0.1")

        @BeforeClass
        @JvmStatic
        fun prepare() = SandboxSmokeTest.prepareRootfs()
    }
}
