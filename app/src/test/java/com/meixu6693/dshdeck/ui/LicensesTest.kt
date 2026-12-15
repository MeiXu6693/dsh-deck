package com.meixu6693.dshdeck.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.meixu6693.dshdeck.about.ui.Licenses

class LicensesTest {
    /** 单元测试的工作目录是 app/;仓库根目录在上一级。 */
    private val notices = File("../licenses/THIRD_PARTY_NOTICES.md").takeIf { it.isFile } ?: File("licenses/THIRD_PARTY_NOTICES.md")

    @Test
    fun everyNoticeEntryShown() {
        val headings = notices.readLines().filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }
        assertTrue("notices has headings", headings.size >= 16)
        val shown = Licenses.ENTRIES.map { it.name }
        headings.forEach { assertTrue("missing on licenses screen: $it", it in shown) }
        assertEquals("Deck", shown.first())
    }

    @Test
    fun gplSourceOfferPresent() {
        val byName = Licenses.ENTRIES.associateBy { it.name }
        assertEquals("AGPL-3.0-only", byName.getValue("Deck").license)
        assertEquals("AGPL-3.0-or-later", byName.getValue("Appine runtime").license)
        assertTrue(byName.containsKey("Node.js"))
        assertTrue(byName.containsKey("DeepSeek Harness (DSH)"))
        assertTrue(byName.containsKey("Koffi"))
        assertTrue(byName.containsKey("pnpm"))
        assertEquals("Apache-2.0", byName.getValue("Apache Commons Compress").license)
        listOf("OkHttp", "Okio", "kotlinx.coroutines", "kotlinx.serialization", "Kotlin 标准库", "AndroidX(含 Jetpack Compose)")
            .forEach { assertEquals(it, "Apache-2.0", byName.getValue(it).license) }
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("Alpine"))
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("待核") || Licenses.GPL_SOURCE_OFFER.contains("复核"))
        assertTrue(byName.getValue("Alpine Linux").note.contains("Appine"))
        assertEquals("0BSD", byName.getValue("XZ for Java").license)
    }

    /** 「开源许可」页逐个列出自带运行环境里的软件包,每个都有许可证。 */
    @Test
    fun runtimePackagesListed() {
        val manifest = File("src/main/assets/runtime/packages.json")
        val entries = Licenses.runtimePackages(manifest.readText())
        assertTrue(entries.size >= 20)
        listOf("busybox", "musl", "bash", "alpine-baselayout").forEach { n -> assertTrue(n, entries.any { it.name == n }) }
        entries.forEach { assertTrue(it.name, it.license.isNotBlank() && it.note.startsWith("版本 ")) }
    }
}
