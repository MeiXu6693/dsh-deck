package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** Tests the Appine execution adapter against a scripted driver (no native library on JVM). */
class AppineRuntimeTest {
    private class FakeDriver : AppineDriver {
        var waiting: java.util.concurrent.CountDownLatch? = null
        val closes = AtomicInteger()
        val calls = mutableListOf<String>()
        val storePaths = mutableSetOf<String>()
        var stopBeforeNode = false
        val spawned = mutableListOf<Triple<String, List<String>, List<String>>>()
        val started = Collections.synchronizedList(mutableListOf<String>())
        val stopped = Collections.synchronizedList(mutableListOf<Long>())
        val written = Collections.synchronizedList(mutableListOf<ByteArray>())
        var output = ByteArray(0)
        var exit = 0
        private val outOffset = AtomicInteger(0)
        private val nextId = AtomicInteger(1)
        private val nextConsole = AtomicInteger(0)

        override fun importRootfs(store: String, tarball: String) { calls += "import:$store" }
        override fun start(store: String, tier: Int, gpu: Boolean): Long {
            started += store
            return nextId.getAndIncrement().toLong()
        }
        override fun openConsole(machine: Long, rows: Int, cols: Int): Int = nextConsole.getAndIncrement()
        override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int {
            spawned += Triple(program, argv.toList(), env.toList())
            if (stopBeforeNode && "/usr/bin/node" in argv) return -1
            outOffset.set(0)
            return nextId.getAndIncrement()
        }
        override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) { storePaths += path }
        override fun readFile(store: String, path: String): ByteArray? = null
        override fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int {
            written += input.copyOfRange(offset, offset + count)
            return count
        }
        override fun resize(machine: Long, console: Int, rows: Int, cols: Int) {}
        override fun closeConsole(machine: Long, console: Int) {
            closes.incrementAndGet()
            waiting?.countDown()
        }
        override fun read(machine: Long, console: Int, buffer: ByteArray): Int {
            val start = outOffset.get()
            val remaining = output.size - start
            if (remaining <= 0) return -1
            val n = minOf(remaining, buffer.size)
            System.arraycopy(output, start, buffer, 0, n)
            outOffset.set(start + n)
            return n
        }
        override fun waitFor(machine: Long, pid: Int): Int {
            waiting?.await(5, java.util.concurrent.TimeUnit.SECONDS)
            return exit
        }
        override fun stop(machine: Long) { stopped += machine }
    }

    private val store = Files.createTempDirectory("appine-store").toFile()

    @Test
    fun mixedLegacyTreesReachWebHostSpawnWithoutReadingLargeArtifacts(): Unit = runBlocking {
        val temp = Files.createTempDirectory("upgrade").toFile()
        try {
            val dirs = SandboxDirs(temp.resolve("sandbox"), temp.resolve("tmp"), temp.resolve("lib"),
                JVM_GATE, com.meixu6693.dshdeck.core.workspace.SandboxTree())
            dirs.rootfs.mkdirs()
            val home = temp.resolve("home").apply { mkdirs() }
            val work = dirs.work.resolve("c-old").apply { mkdirs() }
            repeat(4097) { work.resolve("$it").writeText("file") }
            for (dir in listOf(home, work)) {
                val large = dir.resolve("archive")
                java.io.RandomAccessFile(large, "rw").use { it.setLength((64L shl 20) + 1) }
                Files.createSymbolicLink(dir.resolve("link").toPath(), large.toPath())
            }
            home.resolve("profile.json").writeText("{}")
            val driver = FakeDriver().apply { stopBeforeNode = true }
            val notices = mutableListOf<Int>()
            val sandbox = AndroidSandbox(dirs, { com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready(false) },
                { emptyList() }, appine = AppineRuntime(driver), notifyOverflow = { _, count -> notices.add(count) })
            // Deliberately stop at the native process boundary. DSH itself is a device test.
            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    sandbox.openProcess("c:harness-host", listOf("/usr/bin/node", "bin.js"), "/workspace",
                        emptyMap(), dirs.rootfs, harnessHome = home, sharedHarnessWorkspaces = true)
                }
            }
            assertTrue("/usr/bin/node" in driver.spawned.last().second)
            assertEquals(listOf(1, 1), notices)
            assertTrue("/workspace/c-old/4096" in driver.storePaths)
            assertTrue("/opt/deck-dsh-home/profile.json" in driver.storePaths)
            assertFalse(driver.storePaths.any { it.endsWith("/archive") || it.endsWith("/link") })
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun runWrapsCwdAndPreservesArgv() = runBlocking {
        val driver = FakeDriver()
        driver.output = "out\nerr\n".toByteArray()
        driver.exit = 3
        val runtime = AppineRuntime(driver)
        val outcome = runtime.run(
            store, listOf("/bin/sh", "-lc", "echo 中文;", "arg with space"), "/workspace/c-1",
            AppineEnvironment.base(network = false), timeoutMs = 5_000,
        )
        assertEquals(3, outcome.exitCode)
        assertEquals("out\nerr\n", String(outcome.output))
        assertFalse(outcome.timedOut)
        assertEquals(1, driver.started.size)
        assertEquals(1, driver.stopped.size)
        val (program, argv, env) = driver.spawned.single()
        assertEquals("/bin/sh", program)
        assertEquals("sh", argv[0])
        assertEquals("cd \"\$1\" || exit 125; shift; exec \"\$@\"", argv[2])
        assertEquals("--", argv[3])
        assertEquals("/workspace/c-1", argv[4])
        assertEquals("5", argv[argv.indexOf("/usr/bin/timeout") + 3])
        assertTrue(argv.contains("/usr/bin/timeout"))
        assertEquals(listOf("/bin/sh", "-lc", "echo 中文;", "arg with space"), argv.takeLast(4))
        assertTrue(env.any { it.startsWith("PATH=") })
        assertTrue(env.any { it.startsWith("HOME=") })
        assertTrue(env.any { it.startsWith("TZ=") && it.length > 3 })
    }

    @Test
    fun hostDeadlineClosesStalledConsoleAndNextCommandSucceeds() = runBlocking {
        val driver = FakeDriver()
        val runtime = AppineRuntime(driver)
        driver.waiting = java.util.concurrent.CountDownLatch(1)
        val env = AppineEnvironment.base(network = false)
        val result = runtime.run(store, listOf("sleep", "30"), "/", env, 150)
        assertTrue(result.timedOut)
        assertEquals(124, result.exitCode)
        assertTrue(result.durationMs in 150L..2500L)
        assertEquals(1, driver.closes.get())
        assertEquals(1, driver.stopped.size)
        driver.waiting = null
        driver.exit = 124
        assertFalse(runtime.run(store, listOf("false"), "/", env, 500).timedOut)
        driver.exit = 0
        assertEquals(0, runtime.run(store, listOf("true"), "/", env, 500).exitCode)
    }

    @Test
    fun timeoutWrapperOnlyWhenLimited() = runBlocking {
        val driver = FakeDriver()
        val runtime = AppineRuntime(driver)
        runtime.run(store, listOf("true"), "/", AppineEnvironment.base(network = false), timeoutMs = 0)
        assertFalse(driver.spawned.single().second.contains("/usr/bin/timeout"))
        driver.spawned.clear()
        driver.output = ByteArray(0)
        runtime.run(store, listOf("true"), "/", AppineEnvironment.base(network = false), timeoutMs = 1_200)
        assertTrue(driver.spawned.single().second.contains("/usr/bin/timeout"))
        assertEquals("2", driver.spawned.single().second[driver.spawned.single().second.indexOf("/usr/bin/timeout") + 3])
    }

    @Test
    fun environmentRejectsReservedAndInvalidValues() {
        val base = AppineEnvironment.base(network = false)
        assertTrue(base.containsKey("PATH"))
        assertFalse(base.containsKey("npm_config_registry"))
        assertFalse(base.keys.any { it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy") })
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("PATH" to "/x")) }
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("1BAD" to "x")) }
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("OK" to "a\u0000b")) }
        assertTrue(AppineEnvironment.base(network = false, extra = mapOf("HOME" to "/workspace")).getValue("HOME") == "/workspace")
        val proxied = AppineEnvironment.base(network = true, proxy = "http://127.0.0.1:8080")
        assertEquals("http://127.0.0.1:8080", proxied["HTTP_PROXY"])
        assertEquals(ProcRunner.NO_PROXY, proxied["NO_PROXY"])
        assertFalse(AppineEnvironment.base(network = false, proxy = "http://x").containsKey("HTTP_PROXY"))
    }

    @Test
    fun outputIsBoundedAndDroppedBytesCounted() {
        val collector = BoundedOutput(8)
        collector.append("abcdef".toByteArray(), 6)
        collector.append("ghijkl".toByteArray(), 6)
        val (bytes, dropped) = collector.snapshot()
        assertEquals("abcdefgh", String(bytes))
        assertEquals(4L, dropped)
    }

    @Test
    fun runtimeRejectsMissingStore() {
        val runtime = AppineRuntime(FakeDriver())
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { runtime.run(File(store, "missing"), listOf("true"), "/", emptyMap(), 1000) }
        }
    }
}
