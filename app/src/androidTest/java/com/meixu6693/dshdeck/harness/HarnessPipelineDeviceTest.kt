package com.meixu6693.dshdeck.harness

import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxSmokeTest
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in, requires a disposable runtime and tools/harness/fixtures/android-host.mjs
 * under sandbox-test/web-fixture. Never opens the user's DSH home or reads credentials. */
class HarnessPipelineDeviceTest {
    @Test fun sessionsFilesCommandsAndTerminals() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName.endsWith(".dev"))
        val dirs = SandboxSmokeTest.testDirs
        val runtime = File(dirs.root, "web-fixture")
        val fixture = File(runtime, "android-host.mjs")
        assumeTrue(fixture.isFile && File(runtime, "node_modules/@deepseek-ai/dsh/lib/bin.js").isFile)
        SandboxSmokeTest.prepareTestSandbox()
        HostRuntimePatches.apply(context, runtime)
        Toolbox.ensure(context)
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = false) }, { emptyList() })
        val config = Files.createTempDirectory(context.cacheDir.toPath(), "pipe-").toFile()
        val home = File(config, "profile").apply { mkdir() }
        val report = File(context.cacheDir, "pipeline-result").apply { writeText("stage setup\n") }
        val secret = UUID.randomUUID().toString()
        val control = HarnessHostControl(File(config, "control.sock"))
        val backend = HarnessBashSandbox(context, sandbox, control::sessionCwd, File(config, "sandbox.sock"), null, secret)
        try {
            context.assets.list("harness").orEmpty().filter { it.endsWith(".mjs") || it.endsWith(".cjs") }.forEach {
                context.assets.open("harness/$it").use { input -> File(config, it).outputStream().use { input.copyTo(it) } }
            }
            val base = context.assets.open("harness/deck-web.yml").bufferedReader().use { it.readText() }
            val patch = File(config, "deck-web.yml")
            patch.writeText(base.replace("__DECK_CONFIG__", config.canonicalPath) +
                "\n- insert:\n    - id: deck-sandbox-fixture\n      name: ${fixture.canonicalPath}\n")
            backend.start()
            val argv = listOf("/usr/bin/node", "--require", "/opt/deck-config/android-session-publish.cjs",
                "/opt/deck-harness/node_modules/@deepseek-ai/dsh/lib/bin.js", "--profile", "web",
                "--patch", "/opt/deck-config/deck-web.yml", "--host", "127.0.0.1", "--port", "0", "--no-open")
            val env = mapOf("DECK_SESSION_CONTROLLER_SHIM" to "0", "DECK_ANDROID_SANDBOX_KEY" to secret,
                "DECK_SHARED_WORKSPACES" to "1", "DECK_TEST_DEVICE" to "1", "DECK_TEST_REPORT" to report.path)
            val process = sandbox.openProcess(WorkspaceKey.Conversation("test-web").wire, argv, "", env,
                runtime, config, home, sharedHarnessWorkspaces = true)
            try {
                thread(isDaemon = true) { runCatching { process.stdout.copyTo(java.io.OutputStream.nullOutputStream()) } }
                thread(isDaemon = true) { runCatching { process.stderr.copyTo(java.io.OutputStream.nullOutputStream()) } }
                withTimeout(55_000) {
                    while (process.isAlive() && !report.readText().contains("PASS") && !report.readText().contains("FAIL")) delay(100)
                }
                val result = report.readText()
                assertTrue(result, result.endsWith("PASS\n"))
            } finally {
                process.close()
            }
        } finally {
            backend.close()
            RootfsExtractor.deleteTree(config)
        }
    }
}
