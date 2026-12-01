package com.meixu6693.dshdeck.plugin

import com.meixu6693.dshdeck.core.learn.skills.PLUGIN_KIND
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 仓库里的笔记示例要和当前阶段的校验规则一致:P1a 能装,工具版/连接器版留给后续阶段。 */
class PluginSampleTest {
    @get:Rule val tmp = TemporaryFolder()

    private val examples: File by lazy {
        var dir = File(System.getProperty("user.dir")).canonicalFile
        while (dir.parentFile != null && !File(dir, "plugins/examples").isDirectory) dir = dir.parentFile!!
        check(File(dir, "plugins/examples").isDirectory) { "plugins/examples not found from ${System.getProperty("user.dir")}" }
        File(dir, "plugins/examples")
    }

    private val notes get() = File(examples, "com.example.notes")

    @Test fun p1aSampleManifestIsValid() {
        val m = PluginManifest.parse(File(notes, "manifest.json").readText())
        assertEquals("com.example.notes", m.id)
        assertEquals(listOf("notes"), m.skills.map { it.name })
        assertTrue(m.validate("0.1.33").isEmpty())
        assertTrue(File(notes, "skills/notes/SKILL.md").isFile)
    }

    @Test fun p1aSampleInstallsAndItsSkillIsReadable() {
        val zip = File(tmp.root, "notes.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            add(z, File(notes, "manifest.json"), "manifest.json")
            val skills = File(notes, "skills")
            for (f in skills.walkTopDown().filter { it.isFile }) {
                add(z, f, f.relativeTo(notes).invariantSeparatorsPath)
            }
        }
        val files = tmp.newFolder("files")
        val record = PluginInstaller(files, appVersion = "0.1.33").installZip(zip).getOrThrow()
        assertEquals(record.skillNames, listOf("notes"))

        val registry = PluginRegistry(files, CoroutineScope(Dispatchers.Unconfined), appVersion = "0.1.33")
        val info = registry.skillsProvider.entries().single()
        assertEquals("com.example.notes/notes", info.name)
        assertEquals(PLUGIN_KIND, info.kind)
        val body = registry.skillsProvider.read(info, "SKILL.md").orEmpty()
        assertTrue(body.contains("笔记"))
        assertTrue(body.contains("连接器"))
    }

    @Test fun fullManifestRejectedForNonShScriptAndPermissions() {
        val m = PluginManifest.parse(File(notes, "manifest.full.json").readText())
        val problems = m.validate("0.1.33")
        assertTrue(problems.toString(), PluginManifest.ERR_INVALID_PERMISSION in problems)
        assertTrue(problems.toString(), PluginManifest.ERR_SCRIPT_NOT_SH in problems)
        assertTrue(File(notes, "scripts/send.py").isFile)
    }

    @Test fun connectorManifestAwaitsP4() {
        val m = PluginManifest.parse(File(examples, "com.example.notes-connector/manifest.json").readText())
        assertEquals("connector", m.kind)
        assertTrue(PluginManifest.ERR_KIND in m.validate("0.1.33"))
    }

    private fun add(z: ZipOutputStream, file: File, name: String) {
        z.putNextEntry(ZipEntry(name))
        z.write(file.readBytes())
        z.closeEntry()
    }
}
