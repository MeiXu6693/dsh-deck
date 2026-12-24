package com.meixu6693.dshdeck.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An update can only offer a uniquely identified release for an arm64 phone. */
class ReleasesTest {

    private val base = "https://github.com/owner/repo/releases"

    @Test
    fun pageWithoutAssetsOffersTheReleasePageOnly() {
        val info = Releases.fromPage("v0.1.60", null, listOf("arm64-v8a"), base)
        assertEquals("0.1.60", info.version)
        assertEquals("$base/tag/v0.1.60", info.pageUrl)
        assertNull(info.apkUrl)
    }

    @Test
    fun wrongVersionAndAmbiguousBuildsAreNotOffered() {
        val valid = "Deck-Harness-v1.2.3-arm64.apk"
        fun select(vararg names: String) = Releases.fromPage("v1.2.3", names.map {
            Releases.ReleaseAsset(it, "$base/download/v1.2.3/$it")
        }, listOf("arm64-v8a"), base).apkUrl
        for (name in listOf("Deck-Dev-v1.2.3-arm64.apk", "Deck-Harness-v1.2.3.apk", "Deck-Harness-v1.2.4-arm64.apk",
            "Deck-Harness-v1.2.3-unsigned-arm64.apk")) assertNull(select(name))
        assertNull(select(valid, valid))
        assertEquals("$base/download/v1.2.3/$valid", select(valid))
    }

    @Test fun anIncompatibleDeviceCannotSelectTheArm64Package() {
        val assets = listOf(Releases.ReleaseAsset("Deck-Harness-v1.0.0-arm64.apk", "$base/download/v1.0.0/Deck-Harness-v1.0.0-arm64.apk"))
        for (device in listOf(emptyList(), listOf("x86_64"), listOf("armeabi-v7a"))) {
            assertNull(Releases.fromPage("v1.0.0", assets, device, base).apkUrl)
        }
    }

    @Test
    fun abiSpecificAssetWinsForMatchingDevice() {
        val assets = listOf(
            Releases.ReleaseAsset("Deck-Harness-v0.1.60.apk", "https://x/u.apk"),
            Releases.ReleaseAsset("Deck-Harness-v0.1.60-arm64.apk", "$base/download/v0.1.60/Deck-Harness-v0.1.60-arm64.apk"),
        )
        val info = Releases.fromPage("v0.1.60", assets, listOf("arm64-v8a"), base)
        assertEquals("$base/download/v0.1.60/Deck-Harness-v0.1.60-arm64.apk", info.apkUrl)
    }

    @Test
    fun noDownloadWhenOnlyAnotherAbiIsPublished() {
        val assets = listOf(Releases.ReleaseAsset("Deck-Harness-v0.1.60-x86_64.apk", "https://x/x86.apk"))
        val info = Releases.fromPage("v0.1.60", assets, listOf("arm64-v8a"), base)
        assertNull(info.apkUrl)
        assertEquals("$base/tag/v0.1.60", info.pageUrl)
    }

    @Test fun releaseMetadataCannotRedirectTheProjectPage() {
        val info = Releases.fromGitHub("""{"tag_name":"v1.2.3","html_url":"https://other.invalid"}""", listOf("arm64-v8a"))
        assertEquals("${DeckLinks.RELEASES}/tag/v1.2.3", info.pageUrl)
    }

    @Test fun devChannelUsesTheDevApkName() {
        val tag = "v0.1.118-dev.2"
        val name = "DSH-Deck-$tag-dev-arm64.apk"
        val url = "$base/download/$tag/$name"
        val info = Releases.fromPage(
            tag, listOf(Releases.ReleaseAsset(name, url)), listOf("arm64-v8a"), base, dev = true,
        )
        assertEquals("0.1.118-dev.2", info.version)
        assertEquals(url, info.apkUrl)
        assertNull(Releases.fromPage(
            tag,
            listOf(Releases.ReleaseAsset("Deck-Harness-$tag-arm64.apk", "$base/download/$tag/Deck-Harness-$tag-arm64.apk")),
            listOf("arm64-v8a"), base, dev = true,
        ).apkUrl)
    }

    @Test fun devReleaseListPicksNewestPreReleaseOnly() {
        fun release(tag: String, dev: Boolean = false): String {
            val name = if (dev) "DSH-Deck-$tag-dev-arm64.apk" else "Deck-Harness-$tag-arm64.apk"
            return """{"tag_name":"$tag","name":"$tag","body":"notes","draft":false,"prerelease":$dev,"assets":[{"name":"$name","browser_download_url":"${DeckLinks.RELEASES}/download/$tag/$name","size":10,"digest":"sha256:${"a".repeat(64)}"}]}"""
        }
        val list = "[${release("v0.1.118-dev.1", true)},${release("v0.1.118-dev.2", true)},${release("v0.1.118")},{\"tag_name\":\"v0.1.118-dev.3\",\"draft\":true,\"assets\":[]}]"
        val info = Releases.fromGitHubList(list, listOf("arm64-v8a"))
        assertEquals("0.1.118-dev.2", info?.version)
        assertEquals("DSH-Deck-v0.1.118-dev.2-dev-arm64.apk", info?.apkUrl?.substringAfterLast('/'))
    }
}
