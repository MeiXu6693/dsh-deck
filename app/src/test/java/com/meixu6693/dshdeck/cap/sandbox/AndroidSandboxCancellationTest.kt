package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import java.io.File
import java.io.IOException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidSandboxCancellationTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dirs by lazy {
        SandboxDirs(tmp.newFolder("sandbox"), tmp.newFolder("lib"), JVM_GATE, SandboxTree()).apply {
            rootfs.mkdirs()
            work.resolve("c-stop").mkdirs()
            work.resolve("c-stop/draft").writeText("old")
        }
    }
    private val draft get() = dirs.work.resolve("c-stop/draft")
    private val pending get() = dirs.root.resolve("work-journal.json.active")
    private val launcher get() = File(tmp.root, "launcher")
    private fun sandbox() = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() },
        guest = JanuxRuntime(launcher, dirs.rootfs, JVM_GATE))

    // Stand in for the Janux executable. The process lifecycle, listing parser and writeback are real.
    private suspend fun interrupt(afterWrite: () -> Unit = {}) = coroutineScope {
        launcher.writeText("""
            #!/bin/sh
            set -eu
            test "${'$'}1" = --fake-root
            cd "${'$'}2/workspace"
            for arg do :; done
            case "${'$'}arg" in
                edit)
                    printf changed > c-stop/draft
                    printf partial > c-stop/new
                    : > ../written
                    exec sleep 30 ;;
                read) cat c-stop/draft ;;
                /workspace)
                    printf 'ENTRIES\000'
                    for f in ./c-stop/*; do printf 'f%s\000' "${'$'}f"; done
                    printf 'END\000' ;;
                *) exit 1 ;;
            esac
        """.trimIndent())
        assumeTrue(launcher.setExecutable(true))
        val adapter = sandbox()
        val command = launch { adapter.run("stop", listOf("edit"), null, 0) {} }
        try {
            withTimeout(5_000) { while (!dirs.rootfs.resolve("written").exists()) delay(10) }
            afterWrite()
        } finally {
            command.cancelAndJoin()
        }
        assertTrue(command.isCancelled)
    }

    @Test fun cancellationKeepsWrittenBytesAcrossReopen() = runBlocking {
        interrupt()
        assertEquals("changed", draft.readText())
        assertEquals("partial", dirs.work.resolve("c-stop/new").readText())
        assertFalse(pending.exists())
        assertEquals("changed", sandbox().run("stop", listOf("read"), null, 5_000) {}.output)
    }

    @Test fun conflictPreservesCancellationAndLeavesRecoveryPending() = runBlocking {
        interrupt { draft.writeText("concurrent host edit") }
        assertEquals("concurrent host edit", draft.readText())
        assertEquals("changed", dirs.rootfs.resolve("workspace/c-stop/draft").readText())
        assertTrue(pending.isFile)
    }

    @Test fun missingExecutableDoesNotAttemptWriteback() {
        assertThrows(IOException::class.java) {
            runBlocking { sandbox().run("stop", listOf("edit"), null, 5_000) {} }
        }
        assertEquals("old", draft.readText())
        assertFalse(pending.exists())
    }
}
