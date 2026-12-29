package com.meixu6693.dshdeck.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareIntentsTest {
    @Test fun shareTextEnforcesTheBoundaryBeforeIntake() {
        fun parse(text: String) = parseShareInput<String>(
            multiple = false,
            type = "text/plain",
            text = text,
            streamUris = emptyList(),
            clipUris = emptyList(),
            clipItemCount = 0,
            malformedStream = false,
        )
        val atLimit = "文".repeat(100_000)
        assertEquals(ParsedShare.Text(atLimit), parse(atLimit))
        assertEquals(ParsedShare.Rejected, parse(atLimit + "文"))
    }

    @Test fun singleShareAcceptsTextOrOneFileAndRejectsMultipleClipItems() {
        assertEquals(
            ParsedShare.Text("hello"),
            parseShareInput<String>(
                multiple = false,
                type = "text/plain; charset=utf-8",
                text = "hello",
                streamUris = emptyList(),
                clipUris = emptyList(),
                clipItemCount = 0,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Files("caption", listOf("content://a/1"), "image/png", setOf("content://a/1")),
            parseShareInput(
                multiple = false,
                type = "image/png",
                text = "caption",
                streamUris = listOf("content://a/1"),
                clipUris = listOf("content://a/1"),
                clipItemCount = 1,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput(
                multiple = false,
                type = "image/png",
                text = "",
                streamUris = listOf("content://a/1"),
                clipUris = listOf("content://a/1", "content://a/2"),
                clipItemCount = 2,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput(
                multiple = false,
                type = "image/png",
                text = "",
                streamUris = listOf("content://a/1"),
                clipUris = listOf("content://a/2"),
                clipItemCount = 1,
                malformedStream = false,
            ),
        )
    }

    @Test fun multipleShareAcceptsStreamsAndClipOnlyAndDeduplicates() {
        val uris = listOf("content://a/1", "content://a/2", "content://a/1")
        assertEquals(
            ParsedShare.Files("一起看", listOf("content://a/1", "content://a/2"), "*/*", setOf("content://a/1", "content://a/2"), overLimit = 0),
            parseShareInput(
                multiple = true,
                type = "*/*",
                text = "一起看",
                streamUris = uris,
                clipUris = uris,
                clipItemCount = 3,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Files("", listOf("content://a/1", "content://a/2"), "application/pdf", setOf("content://a/1", "content://a/2"), overLimit = 0),
            parseShareInput(
                multiple = true,
                type = "application/pdf",
                text = "",
                streamUris = emptyList(),
                clipUris = listOf("content://a/1", "content://a/2"),
                clipItemCount = 2,
                malformedStream = false,
            ),
        )
    }

    @Test fun multipleShareCapsAtLimitAndReportsOverLimit() {
        val uris = (1..12).map { "content://a/$it" }
        val parsed = parseShareInput(
            multiple = true,
            type = "image/*",
            text = "batch",
            streamUris = uris,
            clipUris = uris,
            clipItemCount = 12,
            malformedStream = false,
        )
        assertEquals(
            ParsedShare.Files("batch", uris.take(AttachTray.LIMIT), "image/*", uris.toSet(), overLimit = 3),
            parsed,
        )
    }

    @Test fun multipleShareRejectsMismatchedOrMalformedOrOversizedPayloads() {
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput(
                multiple = true,
                type = "*/*",
                text = "",
                streamUris = listOf("content://a/1", "content://a/2"),
                clipUris = listOf("content://a/1", "content://a/3"),
                clipItemCount = 2,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput<String>(
                multiple = true,
                type = "*/*",
                text = "",
                streamUris = emptyList(),
                clipUris = emptyList(),
                clipItemCount = 0,
                malformedStream = true,
            ),
        )
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput(
                multiple = true,
                type = "*/*",
                text = "x".repeat(100_001),
                streamUris = listOf("content://a/1"),
                clipUris = listOf("content://a/1"),
                clipItemCount = 1,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Rejected,
            parseShareInput<String>(
                multiple = true,
                type = "*/*",
                text = "only text with wildcard type",
                streamUris = emptyList(),
                clipUris = emptyList(),
                clipItemCount = 0,
                malformedStream = false,
            ),
        )
        assertEquals(
            ParsedShare.Text("multi text"),
            parseShareInput<String>(
                multiple = true,
                type = "text/plain",
                text = "multi text",
                streamUris = emptyList(),
                clipUris = emptyList(),
                clipItemCount = 0,
                malformedStream = false,
            ),
        )
    }

    @Test fun streamExtraNormalizesEverySenderShape() {
        // 单个 Uri(最常见)
        assertEquals(listOf("content://a/1"), normalizeStreamExtra("content://a/1") { it as? String })
        // 列表
        assertEquals(
            listOf("content://a/1", "content://a/2"),
            normalizeStreamExtra(listOf("content://a/1", "content://a/2")) { it as? String },
        )
        // Parcelable 数组
        assertEquals(
            listOf("content://a/1", "content://a/2"),
            normalizeStreamExtra(arrayOf("content://a/1", "content://a/2")) { it as? String },
        )
        // 列表里混入不认识的值:整份不可信,交给调用方拒收
        assertNull(normalizeStreamExtra(listOf("content://a/1", 42)) { it as? String })
        // 完全不是 URI 的 extra:同样拒收
        assertNull(normalizeStreamExtra(42) { it as? String })
        // 没有 extra 就是空
        assertEquals(emptyList<String>(), normalizeStreamExtra(null) { it as? String })
    }

    @Test fun singleSendCarryingSeveralStreamsIsReadAsMultipleFiles() {
        assertEquals(
            ParsedShare.Files(
                "几张图",
                listOf("content://a/1", "content://a/2"),
                "image/png",
                emptySet(),
                overLimit = 0,
            ),
            parseShareInput(
                multiple = false,
                type = "image/png",
                text = "几张图",
                streamUris = listOf("content://a/1", "content://a/2"),
                clipUris = emptyList(),
                clipItemCount = 0,
                malformedStream = false,
            ),
        )
    }
}
