package com.meixu6693.dshdeck.about

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element

class ApkUpdateFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun appDownloadUsesOnlyTheDeclaredPrivateRootEvenWithoutExternalStorage() {
        val internal = temp.newFolder("files")
        val files = ApkUpdateFiles(internal) { error("Unexpected external storage access") }
        val target = files.prepare(viaApp = true, resume = null)
        val paths = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/xml/update_files.xml")).documentElement.getElementsByTagName("*")
        assertEquals(1, paths.length)
        val root = paths.item(0) as Element
        assertEquals("files-path", root.tagName)
        assertEquals("apk-updates/", root.getAttribute("path"))
        assertEquals(internal.resolve(root.getAttribute("path")), target.parentFile)
        assertEquals(target.parentFile, ProxiedApkDownload.partial(target).parentFile)
        assertTrue(target.parentFile!!.isDirectory)
    }

    @Test fun systemAndAppDownloadsCleanOnlyTheirOwnDirectoriesAndKeepTheResumablePart() {
        val internal = temp.newFolder("files")
        val downloads = temp.newFolder("secondary", "Download")
        val files = ApkUpdateFiles(internal) { downloads }
        val system = files.prepare(viaApp = false, resume = null).apply { writeText("system") }
        assertEquals(downloads.resolve("updates"), system.parentFile)
        val target = files.prepare(viaApp = true, resume = null)
        val part = ProxiedApkDownload.partial(target).apply { writeText("partial") }
        val stale = File(target.parentFile, "update-old.apk").apply { writeText("old") }
        val unrelated = File(system.parentFile, "other.apk").apply { writeText("keep") }

        val reopened = ApkUpdateFiles(internal) { null }
        val resume = reopened.recorded(viaApp = true, name = target.name)
        assertEquals(target, reopened.prepare(viaApp = true, resume = resume))
        assertEquals("partial", part.readText())
        assertFalse(stale.exists())
        assertEquals("system", system.readText())
        files.prepare(viaApp = false, resume = null)
        assertFalse(system.exists())
        assertEquals("keep", unrelated.readText())
        assertTrue(part.isFile)
    }

    @Test fun invalidRecordsCannotRedirectAnUpdateToAnotherDirectory() {
        val files = ApkUpdateFiles(temp.newFolder("files")) { null }
        assertNull(files.recorded(true, "update-subdir/../../other.apk"))
        assertNull(files.recorded(true, "/update-outside.apk"))
        assertNull(files.recorded(false, "update-unmounted.apk"))
        val outside = temp.newFile("update-outside.apk")
        assertThrows(IllegalArgumentException::class.java) { files.prepare(viaApp = true, resume = outside) }
        assertTrue(outside.exists())
    }
}
