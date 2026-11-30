package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class WebUploadStagingTest {

    private fun entry(name: String, content: String) = UploadEntry(name) {
        ByteArrayInputStream(content.toByteArray())
    }

    @Test
    fun copiesFilesAndDedupesNames() {
        val root = Files.createTempDirectory("upload-stage").toFile()
        val result = WebUploadStaging(root).stage(listOf(entry("a.txt", "one"), entry("a.txt", "two")))
        assertTrue(result is WebUploadStaging.Result.Ok)
        val files = (result as WebUploadStaging.Result.Ok).files
        assertEquals(2, files.size)
        assertEquals("one", files[0].readText())
        assertEquals("two", files[1].readText())
        assertTrue(files[0].name != files[1].name)
    }

    @Test
    fun rejectsFilesOverTheSingleLimit() {
        val root = Files.createTempDirectory("upload-stage").toFile()
        val result = WebUploadStaging(root, maxFileBytes = 4, maxTotalBytes = 100)
            .stage(listOf(entry("big.txt", "12345")))
        assertEquals("file_too_large", (result as WebUploadStaging.Result.Failed).reason)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsFilesOverTheTotalLimit() {
        val root = Files.createTempDirectory("upload-stage").toFile()
        val result = WebUploadStaging(root, maxFileBytes = 10, maxTotalBytes = 5)
            .stage(listOf(entry("a.txt", "123"), entry("b.txt", "456")))
        assertEquals("total_too_large", (result as WebUploadStaging.Result.Failed).reason)
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun reportsUnreadableEntries() {
        val root = Files.createTempDirectory("upload-stage").toFile()
        val result = WebUploadStaging(root).stage(listOf(UploadEntry("a.txt") { null }))
        assertEquals("unreadable", (result as WebUploadStaging.Result.Failed).reason)
    }

    @Test
    fun sanitizesDisplayNames() {
        val staging = WebUploadStaging(Files.createTempDirectory("upload-stage").toFile())
        assertEquals("a_b_c.txt", staging.safeName("../a:b\\c.txt"))
        assertEquals("upload.bin", staging.safeName("   "))
        assertEquals("upload.bin", staging.safeName(".."))
        assertTrue(staging.safeName("x".repeat(300)).length <= 120)
    }

    @Test
    fun cleansStagingDirectoriesOlderThanRetention() {
        val root = Files.createTempDirectory("upload-stage").toFile()
        val old = File(root, "old").apply { mkdirs(); setLastModified(System.currentTimeMillis() - WebUploadStaging.RETAIN_MS - 1) }
        val fresh = File(root, "fresh").apply { mkdirs() }
        WebUploadStaging(root).cleanup()
        assertTrue(!old.exists())
        assertTrue(fresh.exists())
    }
}
