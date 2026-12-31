package com.meixu6693.dshdeck.webshell

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FeedbackArchiveTest {
    @get:Rule val temp = TemporaryFolder()
    private val original = "{\"type\":\"session\",\"id\":\"fixture\",\"text\":\"测试\"}\r\n{\"tool\":\"echo  \"}\n".encodeToByteArray()

    private fun session(name: String = "session.v4.jsonl") = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { out ->
            out.putNextEntry(ZipEntry(name))
            out.write(original)
            out.closeEntry()
            listOf("files/private", "child/session.v4.jsonl").forEach {
                out.putNextEntry(ZipEntry(it))
                out.write("not selected".encodeToByteArray())
                out.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun exactRootLogWithOnlySelectedFiles() {
        val target = temp.newFile()
        val bytes = ByteArray(512) { it.toByte() }
        val attachments = List(2) { FeedbackFile("../same.bin") { bytes.inputStream() } }
        FeedbackArchive.write(target, "中文", "test", true, session().inputStream(), attachments, "fixture")
        ZipFile(target).use { zip ->
            assertEquals(4, zip.size())
            assertArrayEquals(original, zip.getInputStream(zip.getEntry("session/session.v4.jsonl")).readBytes())
            for (n in 1..2) {
                assertArrayEquals(bytes, zip.getInputStream(zip.getEntry("attachments/$n/_same.bin")).readBytes())
            }
        }
    }

    @Test fun noSessionAndNoFilesIsValid() {
        val target = temp.newFile()
        FeedbackArchive.write(target, "text", "test", false, null, emptyList())
        ZipFile(target).use { zip ->
            assertEquals(listOf("feedback.json"), zip.entries().asSequence().map { it.name }.toList())
        }
    }

    @Test fun diagnosticsAreIndependentOfSessionAndSelectedFiles() {
        val target = temp.newFile()
        val logs = "host ready\nremote failed network"
        FeedbackArchive.write(target, "text", "test", true, null, emptyList(), diagnostics = logs)
        ZipFile(target).use { zip ->
            assertEquals(listOf("feedback.json", "app/diagnostics.log"), zip.entries().asSequence().map { it.name }.toList())
            assertArrayEquals(logs.encodeToByteArray(), zip.getInputStream(zip.getEntry("app/diagnostics.log")).readBytes())
        }
    }

    @Test fun configFollowsSummaryWithoutAnotherAttachmentOrLog() {
        val message = "描述\n\nDSH 配置摘要\nfixture"
        val config = "# preserve comments\r\n- id: fixture\r\n  note: " + "字".repeat(12001) + "\r\n"
        for (remote in listOf(false, true)) for (included in listOf(false, true)) {
            val target = temp.newFile()
            val source = if (remote) """[{"ns":"example","user":{"enabled":false}}]""" else config
            FeedbackArchive.write(target, message, "test", remote, null, emptyList(), configText = source.takeIf { included })
            ZipFile(target).use { zip ->
                assertEquals(1, zip.size())
                val report = zip.getInputStream(zip.getEntry("feedback.json")).bufferedReader().use { it.readText() }
                val body = Json.parseToJsonElement(report).jsonObject.getValue("message").jsonPrimitive.content
                if (included) {
                    assertTrue(body.startsWith(message + "\n\n"))
                    assertTrue(body.endsWith(source))
                    assertEquals(!remote, body.contains("cordis.patch.yml"))
                } else assertEquals(message, body)
            }
        }
    }

    @Test fun scriptFramesAcceptOnlyDiagnosticCategoriesAndCoordinates() {
        val frame = "promise models TypeError property models:12:13>asset:5:6"
        assertEquals("web +42ms $frame", FeedbackArchive.webEvent(42, frame))
        assertEquals(null, FeedbackArchive.webEvent(-1, frame))
        assertEquals(null, FeedbackArchive.webEvent(1, "$frame\nprivate"))
        assertEquals(null, FeedbackArchive.webEvent(1, "script models Error unknown https://example.invalid:1:2"))
    }

    @Test fun brokenOrUnrelatedExportsFailAsAWhole() {
        val bytes = session("session.jsonl")
        for (invalid in listOf(bytes.copyOf(60), session("another/session.jsonl"), session("photo.jpg"))) {
            assertThrows(FeedbackError::class.java) {
                FeedbackArchive.write(temp.newFile(), "text", "test", true, invalid.inputStream(), emptyList(), "fixture")
            }
        }
    }

    @Test fun onlyTheChosenSessionMayBeSent() {
        assertThrows(FeedbackError::class.java) {
            FeedbackArchive.write(temp.newFile(), "test", "test", true, session().inputStream(),
                emptyList(), "different")
        }
    }

    @Test fun unavailableAttachmentIsNeverSilentlySkipped() {
        assertThrows(FeedbackError::class.java) {
            FeedbackArchive.write(temp.newFile(), "text", "test", false, null,
                listOf(FeedbackFile("absent") { throw IOException() }))
        }
    }

    @Test fun rejectOversizeWhileStreaming() {
        val input = object : InputStream() {
            private val random = java.util.Random(2026)
            private var remaining = FeedbackArchive.LIMIT + 100_000L
            override fun read() = error("use bulk reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(len.toLong(), remaining).toInt()
                remaining -= count
                random.nextBytes(b)
                return count
            }
        }
        assertThrows(FeedbackError::class.java) {
            FeedbackArchive.write(temp.newFile(), "text", "test", false, null,
                listOf(FeedbackFile("large") { input }))
        }
    }
}
