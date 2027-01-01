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
    fun frogRecordingCreditsTheSourceAndOriginalRecorder() {
        val frog = Licenses.ENTRIES.single { it.name == "唤醒应答中的蛙鸣" }
        assertEquals("CC0-1.0", frog.license)
        for (credit in listOf("egomassive", "Frog.ogg", "freesound.org/s/536759", "Craig Smith")) {
            assertTrue(credit, frog.note.contains(credit))
        }
    }

    @Test
    fun gplSourceOfferPresent() {
        val byName = Licenses.ENTRIES.associateBy { it.name }
        assertEquals("MPL-2.0", byName.getValue("Deck").license)
        val design = byName.getValue("交互设计参考")
        assertEquals("Apache-2.0", design.license)
        for (feature in listOf("悬浮窗", "副屏", "手机预览", "智慧助手")) {
            assertTrue(feature, design.note.contains(feature))
        }
        assertEquals("GPL-3.0", byName.getValue("Janux").license)
        val projectLicense = File("../LICENSE").takeIf { it.isFile } ?: File("LICENSE")
        assertEquals(projectLicense.readText(), File("src/main/assets/licenses/MPL-2.0.txt").readText())
        assertEquals("LGPL-2.1-or-later", byName.getValue("Bubblewrap").license)
        assertTrue(byName.containsKey("Node.js"))
        assertTrue(byName.containsKey("DeepSeek Harness (DSH)"))
        assertTrue(byName.containsKey("Koffi"))
        assertTrue(byName.containsKey("pnpm"))
        assertEquals("Apache-2.0", byName.getValue("Apache Commons Compress").license)
        listOf("OkHttp", "Okio", "kotlinx.coroutines", "kotlinx.serialization", "Kotlin 标准库", "AndroidX(含 Jetpack Compose)")
            .forEach { assertEquals(it, "Apache-2.0", byName.getValue(it).license) }
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("Janux") && Licenses.GPL_SOURCE_OFFER.contains("Bubblewrap"))
        assertTrue(Licenses.GPL_SOURCE_OFFER.contains("待核") || Licenses.GPL_SOURCE_OFFER.contains("复核"))
        assertTrue(byName.getValue("Alpine Linux and Nix packages").note.contains("Alpine"))
        assertTrue("XZ for Java" !in byName)
        assertEquals("Apache-2.0", byName.getValue("Apache Commons Compress").license)
        assertEquals("Apache-2.0", byName.getValue("ZXing").license)
        assertEquals("MIT", byName.getValue("xterm.js").license)
    }

    @Test
    fun runtimeLicensesPointToInstalledJanuxPackages() {
        assertTrue(Licenses.RUNTIME_NOTE.contains("apk info -v"))
        assertTrue(Licenses.RUNTIME_NOTE.contains("nix-store -qR"))
        assertTrue(!File("src/main/assets/runtime/packages.json").exists())
    }
}
