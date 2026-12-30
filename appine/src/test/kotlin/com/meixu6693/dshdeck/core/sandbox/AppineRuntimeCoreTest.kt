package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.LocalHosts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    private open class FakeDriver : AppineDriver {
        var waiting: CountDownLatch? = null
        val closes = AtomicInteger()
        val calls = mutableListOf<String>()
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
            outOffset.set(0)
            return nextId.getAndIncrement()
        }
        override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) {}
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
            waiting?.await(5, TimeUnit.SECONDS)
            return exit
        }
        override fun stop(machine: Long) { stopped += machine }
    }

    private val store = Files.createTempDirectory("appine-store").toFile()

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
        driver.waiting = CountDownLatch(1)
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
        assertEquals(
            "https://mirror.example.test",
            AppineEnvironment.base(network = false, extra = mapOf("npm_config_registry" to "https://mirror.example.test"))["npm_config_registry"],
        )
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("PATH" to "/x")) }
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("1BAD" to "x")) }
        assertThrows(IllegalArgumentException::class.java) { AppineEnvironment.base(network = false, extra = mapOf("OK" to "a\u0000b")) }
        assertTrue(AppineEnvironment.base(network = false, extra = mapOf("HOME" to "/workspace")).getValue("HOME") == "/workspace")
        val proxied = AppineEnvironment.base(network = true, proxy = "http://127.0.0.1:8080")
        assertEquals("http://127.0.0.1:8080", proxied["HTTP_PROXY"])
        assertEquals(LocalHosts.NO_PROXY, proxied["NO_PROXY"])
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

    @Test fun directoryListingRequiresCompleteUnambiguousData() {
        fun list(text: String): StoreListing = runBlocking {
            val driver = FakeDriver()
            driver.output = text.toByteArray()
            AppineRuntime(driver).listStore(store, "/workspace")
        }
        val valid = list("FILES\u0000./a b\u0000OTHER\u0000END\u0000")
        assertEquals(listOf("a b"), valid.files)
        assertFalse(valid.confirmsDeletion)
        for (bad in listOf("", "FILES\u0000OTHER\u0000", "FILES\u0000./x\u0000./x\u0000OTHER\u0000END\u0000")) {
            assertThrows(java.io.IOException::class.java) { list(bad) }
        }
    }


    @Test fun failedConsoleAcquisitionReleasesEachNewMachine() {
        val driver = object : FakeDriver() {
            override fun openConsole(machine: Long, rows: Int, cols: Int): Int = throw IOException("open failed")
        }
        val runtime = AppineRuntime(driver)
        val env = AppineEnvironment.base(network = false)
        val actions = listOf<suspend () -> Unit>(
            { runtime.run(store, listOf("true"), "/", env, 500, onStarted = { error("No process was started") }) },
            { runtime.openShell(store, "/", 80, 24, env) },
            { runtime.openProcess(store, listOf("true"), "/", env) },
        )
        for (action in actions) {
            assertThrows(IOException::class.java) { runBlocking { action() } }
            assertEquals(driver.started.size, driver.stopped.size)
        }
        assertEquals(actions.size, driver.stopped.distinct().size)
    }

    @Test fun cancellingACommandClosesTheConsoleAndReturnsTheLease() = runBlocking {
        val entered = CountDownLatch(1)
        val driver = object : FakeDriver() {
            override fun waitFor(machine: Long, pid: Int): Int {
                entered.countDown()
                return super.waitFor(machine, pid)
            }
        }
        driver.waiting = CountDownLatch(1)
        val runtime = AppineRuntime(driver)
        val starts = AtomicInteger()
        val job = launch(Dispatchers.IO) {
            runtime.run(store, listOf("long"), "/", emptyMap(), 0, onStarted = { starts.incrementAndGet() })
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        withTimeout(3000) { job.cancelAndJoin() }
        assertEquals(1, starts.get())
        assertEquals(1, driver.closes.get())
        assertEquals(1, driver.stopped.size)
        assertTrue(driver.written.any { it.contentEquals(byteArrayOf(3)) })
    }

    @Test fun aLateExitAfterResetCannotDropANewMachine() = runBlocking {
        val gates = java.util.concurrent.ConcurrentHashMap<Long, CountDownLatch>()
        val driver = object : FakeDriver() {
            override fun start(store: String, tier: Int, gpu: Boolean) =
                super.start(store, tier, gpu).also { gates[it] = CountDownLatch(1) }

            override fun waitFor(machine: Long, pid: Int): Int {
                gates.getValue(machine).await(5, TimeUnit.SECONDS)
                return 0
            }
        }
        val runtime = AppineRuntime(driver)
        val old = runtime.openShell(store, "/", 80, 24, emptyMap())
        runtime.shutdownAll()
        val last = runtime.openShell(store, "/", 80, 24, emptyMap())
        try {
            gates.getValue(driver.stopped.single()).countDown()
            withTimeout(3000) { old.exited.await() }
            val third = runtime.openShell(store, "/", 80, 24, emptyMap())
            try {
                assertEquals(2, driver.started.size)
                assertEquals(1, driver.stopped.size)
            } finally { third.close() }
        } finally {
            gates.values.forEach { it.countDown() }
            old.close()
            last.close()
        }
    }

    @Test fun progressPreservesUtf8AcrossReadsAndTheFinalPartialLine() = runBlocking {
        val driver = FakeDriver()
        val first = "x".repeat(4095) + "你"
        driver.output = (first + "\r\n完成").toByteArray()
        val lines = mutableListOf<String>()
        val result = AppineRuntime(driver).run(store, listOf("emit"), "/", emptyMap(), 1000) { lines += it }
        assertEquals(listOf(first, "完成"), lines)
        assertTrue(driver.output.contentEquals(result.output))
    }
}
