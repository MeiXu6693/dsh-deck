package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HarnessSkillFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val gate = WorkspaceFileGate(NioFdSys)
    private val skills = HarnessSkillFiles(gate)
    private val manifest = """
        ---
        name: fixture
        description: >-
          A test skill with
          multiline metadata.
        metadata:
          name: nested
        ---
        Run [the script](scripts/check).
    """.trimIndent().replace("\n", "\r\n")

    @Test fun bundlePreservesBytesModesAndEmptyDirectories() {
        val root = temp.newFolder()
        val stage = root.resolve("skill").apply { mkdir() }
        val binary = byteArrayOf(-128, 10, 0, -1)
        val archive = temp.newFile()
        ZipArchiveOutputStream(archive).use {
            it.entry("fixture/", 0x41ED)
            it.entry("fixture/empty/", 0x41ED)
            it.entry("fixture/SKILL.md", 0x81A4, manifest.toByteArray())
            it.entry("fixture/scripts/check", 0x81E8, "#!/bin/sh\nexit 0\n".toByteArray())
            it.entry("fixture/assets/template", 0x81A4, binary)
        }
        assertEquals(HarnessSkillFiles.Skill("fixture", "A test skill with multiline metadata."), skills.extract(archive, stage))
        val snapshot = skills.snapshot(root, "skill")
        assertEquals(manifest, snapshot.markdown)
        assertEquals(0x48, snapshot.entries.getValue("scripts/check").executeBits)
        assertEquals(binary.toList(), stage.resolve("assets/template").readBytes().toList())
        assertEquals(true, snapshot.entries.getValue("empty").directory)
        val edited = root.resolve("edited").apply { mkdir() }
        skills.copyForEdit(root, "skill", snapshot, edited, manifest + "\r\nNew instructions.")
        val after = skills.snapshot(root, "edited")
        assertEquals(listOf("SKILL.md"), HarnessSkillFiles.changes(snapshot, after).map { it.path })
    }

    @Test fun traversalAndSymlinksNeverEscapeStaging() {
        for ((name, mode) in listOf("../outside" to 0x81A4, "scripts/link" to 0xA1FF)) {
            val stage = temp.newFolder()
            val archive = temp.newFile()
            ZipArchiveOutputStream(archive).use {
                it.entry("SKILL.md", 0x81A4, manifest.toByteArray())
                it.entry(name, mode, "outside".toByteArray())
            }
            assertThrows(IllegalArgumentException::class.java) { skills.extract(archive, stage) }
            assertFalse(temp.root.resolve("outside").exists())
            assertFalse(stage.resolve("scripts/link").exists())
        }
    }

    @Test fun validFrontmatterCanEndAtClosingDelimiter() {
        assertEquals("fixture", HarnessSkillFiles.metadata("---\nname: fixture\ndescription: Text\n---").name)
        assertThrows(IllegalArgumentException::class.java) {
            HarnessSkillFiles.metadata("---\nname: one--two\ndescription: Text\n---")
        }
    }

    private fun ZipArchiveOutputStream.entry(path: String, mode: Int, contents: ByteArray = byteArrayOf()) {
        putArchiveEntry(ZipArchiveEntry(path).apply { unixMode = mode })
        write(contents)
        closeArchiveEntry()
    }
}
