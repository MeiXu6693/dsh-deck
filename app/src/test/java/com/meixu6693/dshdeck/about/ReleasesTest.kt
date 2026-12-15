package com.meixu6693.dshdeck.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用内更新链路里最容易错的是 URL 与「该不该给下载按钮」：
 * 这里钉住 fromPage 的兜底地址、以及「只有别的架构的包时不给下载」。
 */
class ReleasesTest {

    private val base = "https://github.com/owner/repo/releases"

    @Test
    fun pageWithoutAssetsFallsBackToReleaseDownloadUrl() {
        val info = Releases.fromPage("v0.1.60", null, listOf("arm64-v8a"), base)
        assertEquals("0.1.60", info.version)
        assertEquals("$base/tag/v0.1.60", info.pageUrl)
        assertEquals("$base/download/v0.1.60/Deck-Harness-v0.1.60.apk", info.apkUrl)
        assertTrue(!info.apkListKnown)
    }

    @Test
    fun universalAssetIsChosenWhenNoAbiSpecificOne() {
        val assets = listOf(Releases.ReleaseAsset("Deck-Harness-v0.1.60.apk", "https://x/u.apk", 1234))
        val info = Releases.fromPage("v0.1.60", assets, listOf("arm64-v8a"), base)
        assertEquals("https://x/u.apk", info.apkUrl)
        assertEquals(1234L, info.apkSize)
        assertTrue(info.apkListKnown)
    }

    @Test
    fun abiSpecificAssetWinsForMatchingDevice() {
        val assets = listOf(
            Releases.ReleaseAsset("Deck-Harness-v0.1.60.apk", "https://x/u.apk"),
            Releases.ReleaseAsset("Deck-Harness-v0.1.60-arm64.apk", "https://x/arm64.apk"),
        )
        val info = Releases.fromPage("v0.1.60", assets, listOf("arm64-v8a"), base)
        assertEquals("https://x/arm64.apk", info.apkUrl)
    }

    @Test
    fun noDownloadWhenOnlyAnotherAbiIsPublished() {
        val assets = listOf(Releases.ReleaseAsset("Deck-Harness-v0.1.60-x86_64.apk", "https://x/x86.apk"))
        val info = Releases.fromPage("v0.1.60", assets, listOf("arm64-v8a"), base)
        assertNull(info.apkUrl)
        assertEquals("$base/tag/v0.1.60", info.pageUrl)
    }
}