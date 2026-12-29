package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDownloadNamesTest {
    @Test
    fun nameRules() {
        assertEquals("report.pdf", DownloadNames.fileName("attachment; filename*=UTF-8''report.pdf; filename=\"old.pdf\"", "https://a/b", null))
        assertEquals("季度报告.pdf", DownloadNames.fileName("attachment; filename*=UTF-8''%E5%AD%A3%E5%BA%A6%E6%8A%A5%E5%91%8A.pdf", "https://a/b", null))
        assertEquals("invoice.pdf", DownloadNames.fileName(null, "https://a.example.com/x/invoice.pdf?token=1", null))
        // 控制字符、双向控制符(能把 exe 伪装成 pdf)、开头的点、反斜杠路径都去掉
        assertEquals("evilfdp.exe", DownloadNames.fileName("attachment; filename=\"evil‮fdp.exe\"", "https://a/b", null))
        assertEquals("a b.txt", DownloadNames.fileName("attachment; filename=\"a\u0000\u0007 b.txt\"", "https://a/b", null))
        assertEquals("x.sh", DownloadNames.fileName("attachment; filename=\"..\\\\..\\\\x.sh\"", "https://a/b", null))
        assertEquals("env", DownloadNames.fileName("attachment; filename=\".env\"", "https://a/b", null))
        assertEquals("download", DownloadNames.fileName("attachment; filename=\"..\"", "https://a.example.com/", null))
        // 名字太长按字节截短,保留扩展名
        val long = DownloadNames.fileName("attachment; filename=\"${"文".repeat(200)}.pdf\"", "https://a/b", null)
        assertTrue(long, long.endsWith(".pdf") && long.toByteArray().size <= 200)
    }

    @Test
    fun namesAreCappedAt80Characters() {
        val n = DownloadNames.fileName("attachment; filename=\"${"a".repeat(150)}.pdf\"", "https://a/b", null)
        assertEquals(80, n.length)
        assertTrue(n.endsWith(".pdf"))
        val cjk = DownloadNames.fileName("attachment; filename=\"${"文".repeat(100)}.pdf\"", "https://a/b", null)
        assertTrue(cjk, cjk.codePointCount(0, cjk.length) <= 80 && cjk.endsWith(".pdf"))
    }

    @Test
    fun suggestedNamePrecedesUrlButCannotSupplyAPath() {
        val url = "https://example.org/from-url.txt"
        assertEquals("报表.pdf", DownloadNames.fileName(null, url, "application/pdf", "../报表"))
        assertEquals("from-url.txt", DownloadNames.fileName(null, url, null, ".."))
        assertEquals("download.txt", DownloadNames.fileName(null, "", "text/plain"))
    }

    @Test
    fun longNamesKeepWholeCodePointsAndShortExtensions() {
        val name = DownloadNames.fileName(null, "", null, "💡".repeat(4096) + ".pdf")
        assertEquals("💡".repeat(49) + ".pdf", name)
        assertEquals("a".repeat(80), DownloadNames.fileName(null, "", null, "a".repeat(200) + "." + "b".repeat(21)))
    }
}
