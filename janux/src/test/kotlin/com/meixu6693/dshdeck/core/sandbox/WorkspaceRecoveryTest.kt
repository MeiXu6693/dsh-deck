package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceRecoveryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gate = WorkspaceFileGate(NioFdSys)
    private val host by lazy { tmp.newFolder("work") }
    private val store by lazy { tmp.newFolder("r") }
    private val journal by lazy { File(tmp.root, "work-journal.json") }
    private val active get() = File(journal.path + ".active")
    private val note get() = File(host, "note")
    private val guest get() = File(store, "workspace/note")
    private val backend by lazy { LocalWorkspaceBackend("work", host, gate, true, privateSnapshot = true) }
    private val notices = mutableListOf<Int>()

    // The launcher only supplies a NUL-framed listing. All data reads and writes use real gated files.
    private val launcher by lazy {
        tmp.newFile("list").apply {
            writeText("""#!/bin/sh
                |set -e
                |test "${'$'}1" = --fake-root
                |cd "${'$'}2/workspace"
                |printf 'ENTRIES\000'
                |for f in ./*; do
                |  if [ -f "${'$'}f" ]; then printf 'f%s\000' "${'$'}f"; fi
                |done
                |printf 'END\000'
            """.trimMargin())
            assumeTrue(setExecutable(true))
        }
    }

    private fun workspace() = GuestWorkspace(
        "work", backend, store, NativeWorkspaceStoreFs(JanuxRuntime(launcher, store, gate)),
        journal = journal, onRecovered = { notices += it },
    )

    @Test fun interruptedGuestEditSurvivesMultipleRestartsAndPublishesOnLastClose() = runBlocking {
        note.writeText("base")
        workspace().apply { open("A"); beginSession() }
        guest.writeText("unsaved")
        repeat(2) {
            workspace().apply { open("A"); beginSession() }
            assertEquals("unsaved", guest.readText())
            assertTrue(active.isFile)
        }
        val next = workspace()
        next.open("A")
        next.beginSession()
        next.beginSession()
        next.endSession()
        assertEquals("base", note.readText())
        next.endSession()
        assertEquals("unsaved", note.readText())
        assertFalse(active.exists())
        assertTrue(notices.isEmpty())
    }

    @Test fun conflictingEditsKeepBothVersionsAndDoNotDuplicateThemOnRetry() = runBlocking {
        note.writeText("base")
        workspace().apply { open("A"); beginSession() }
        note.writeText("host")
        guest.writeText("guest")
        Files.setPosixFilePermissions(guest.toPath(), PosixFilePermissions.fromString("rwx------"))
        val next = workspace()
        next.open("A")
        next.beginSession()
        assertEquals("host", guest.readText())
        val recovered = guest.parentFile!!.listFiles()!!.single { it.name.startsWith("note.deck-recovered-") }
        assertEquals("guest", recovered.readText())
        assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(recovered.toPath()))
        next.endSession()
        assertEquals("guest", File(host, recovered.name).readText())
        workspace().apply { open("A"); beginSession(); endSession() }
        assertEquals(listOf(1), notices)
        assertEquals("host", note.readText())
    }

    @Test fun failedLaunchDoesNotPublishPartialWorkOrDiscardAnEarlierRecovery() = runBlocking {
        note.writeText("original")
        workspace().apply {
            open("A")
            beginSession()
            guest.writeText("partial launch")
            endSession(writeBack = false)
        }
        assertFalse(active.exists())
        workspace().apply {
            open("A")
            beginSession()
            assertEquals("original", guest.readText())
            guest.writeText("uncommitted")
        }
        workspace().apply {
            open("A")
            beginSession()
            endSession(writeBack = false)
        }
        assertTrue(active.exists())
        workspace().apply { open("A"); beginSession(); endSession() }
        assertEquals("uncommitted", note.readText())
    }

    @Test fun firstImportKeepsUntrackedGuestEditsAndSubsequentHostEditsAreOrdinary() = runBlocking {
        note.writeText("host")
        guest.parentFile!!.mkdirs()
        guest.writeText("from older app")
        workspace().apply { open("A"); beginSession(); endSession() }
        assertEquals("from older app", host.listFiles()!!.single { it.name != "note" }.readText())
        note.writeText("updated")
        workspace().apply { open("A"); beginSession(); endSession() }
        assertEquals("updated", guest.readText())
        assertEquals(listOf(1), notices)
    }

    @Test fun staleGenerationAndInvalidBaselineBlockImport() {
        note.writeText("base")
        runBlocking { workspace().apply { open("A"); beginSession() } }
        guest.writeText("keep")
        assertThrows(SandboxError::class.java) {
            runBlocking { workspace().apply { open("B"); beginSession() } }
        }
        active.writeBytes(byteArrayOf(1, 2))
        assertThrows(IOException::class.java) {
            runBlocking { workspace().apply { open("A"); beginSession() } }
        }
        assertEquals("keep", guest.readText())
        assertEquals("base", note.readText())
    }

    @Test fun onlyKnownExecuteBitsRoundTripOnImportEditAndChmod() = runBlocking {
        note.writeText("script")
        Files.setPosixFilePermissions(note.toPath(), PosixFilePermissions.fromString("rwx------"))
        val first = workspace()
        first.open("A")
        first.beginSession()
        assertEquals(64, gate.openRead(store, "workspace/note").use { it.executeBits })
        guest.writeText("edited")
        first.endSession()
        assertEquals(64, gate.openRead(host, "note").use { it.executeBits })
        note.writeText("updated")
        workspace().apply {
            open("A")
            beginSession()
            assertEquals("updated", guest.readText())
            assertEquals(64, gate.openRead(store, "workspace/note").use { it.executeBits })
            Files.setPosixFilePermissions(guest.toPath(), PosixFilePermissions.fromString("rw-------"))
            endSession()
        }
        assertFalse(note.canExecute())
    }

    @Test fun recoveryChecksGenerationAndValidatesEveryBeforeImageBeforeWriting() {
        note.writeText("old")
        File(host, "b").writeText("second")
        val keys = listOf("note", "b")
        val before = keys.associateWith { backend.readData(it)!!.snapshot() }
        val after = keys.associateWith { WorkspaceData("new".encodeToByteArray()).snapshot() }
        WorkspaceJournal(journal, "work", "A").prepare(after, before, backend::readData)
        keys.forEach { File(host, it).writeText("new") }
        assertThrows(IOException::class.java) { runBlocking { workspace().open("B") } }
        val good = journal.readBytes()
        journal.writeBytes(good.copyOf(good.size - 1))
        assertThrows(IOException::class.java) { runBlocking { workspace().open("A") } }
        assertEquals(listOf("new", "new"), keys.map { File(host, it).readText() })
        journal.writeBytes(good)
        runBlocking { workspace().open("A") }
        assertEquals("old", note.readText())
        assertEquals("second", File(host, "b").readText())
        assertFalse(journal.exists())
    }

    @Test fun previousJsonJournalRemainsRecoverable() = runBlocking {
        note.writeText("new")
        val hash = WorkspacePaths.sha256(note.readBytes())
        journal.writeText("""{"domain":"work","entries":[{"path":"note","after":"$hash","existed":true,"base64":"b2xk"}]}""")
        workspace().open("A")
        assertEquals("old", note.readText())
        assertFalse(journal.exists())
        // A legacy journal could have reached disk before the original script was replaced.
        Files.setPosixFilePermissions(note.toPath(), PosixFilePermissions.fromString("rwx------"))
        journal.writeText("""{"domain":"work","entries":[{"path":"note","after":"$hash","existed":true,"base64":"b2xk"}]}""")
        workspace().open("A")
        assertFalse(journal.exists())
        assertEquals(64, gate.openRead(host, "note").use { it.executeBits })
    }
}
