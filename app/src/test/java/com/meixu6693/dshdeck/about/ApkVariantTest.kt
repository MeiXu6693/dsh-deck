package com.meixu6693.dshdeck.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ApkVariantTest {
    private val gecko = ApkVariant.Gecko
    private val standard = ApkVariant.Standard
    private val abis = listOf("arm64-v8a")
    private val root = DeckLinks.RELEASES

    private fun pair(tag: String) = ApkVariant.entries.map { variant ->
        val name = variant.fileName(tag, "-dev." in tag)
        Releases.ReleaseAsset(name, "$root/download/$tag/$name", 100L + variant.codeOffset,
            "sha256:" + variant.codeOffset.toString().repeat(64))
    }

    private fun select(tag: String, variant: ApkVariant, assets: List<Releases.ReleaseAsset> = pair(tag)) =
        Releases.fromPage(tag, assets, abis, root, dev = "-dev." in tag, variant = variant)

    @Test fun eachChannelPreservesTheOldNameAndRequiresOneExactAsset() {
        for (tag in listOf("v0.1.130", "v0.1.130-dev.51")) {
            val assets = pair(tag)
            val prefix = if ('-' in tag) "DSH-Deck-$tag-dev" else "Deck-Harness-$tag"
            assertEquals("$prefix-arm64.apk", select(tag, standard).apkUrl?.substringAfterLast('/'))
            assertEquals("$prefix-gecko-arm64.apk", select(tag, gecko).apkUrl?.substringAfterLast('/'))
            assertEquals(101L, select(tag, gecko).apkSize)
            assertNull(select(tag, gecko, assets.take(1)).apkUrl)
            assertNull(select(tag, gecko, assets + assets.last()).apkUrl)
            assertNull(select(tag, gecko, listOf(assets.last().copy(url = assets.first().url))).apkUrl)
            for (digest in listOf(null, "", "sha256:abcd", "md5:" + "0".repeat(64))) {
                assertNull(select(tag, gecko, assets.take(1) + assets.last().copy(digest = digest)).apkUrl)
            }
        }
    }

    private fun rejected(block: () -> Unit) = assertThrows(ApkRejected::class.java) { block() }

    @Test fun onlyExplicitForwardSwitchMayUseTheInstalledTag() {
        val release = select("v0.1.130", gecko)
        fun switch(to: ReleaseInfo) = ApkIntegrity.requireSelection(to, standard, "0.1.130", false, true)
        switch(release)
        ApkIntegrity.requireVariant(release, "gecko", 131L, "0.1.130", 130L)
        rejected { switch(release.copy(apkDigest = null)) }
        rejected { switch(select("v0.1.129", gecko)) }
        rejected { switch(select("v0.1.131-dev.1", gecko)) }
        rejected { switch(release.copy(apkUrl = select("v0.1.130", standard).apkUrl)) }
        rejected { ApkIntegrity.requireSelection(release, standard, "0.1.130", false, false) }
        rejected { ApkIntegrity.requireSelection(release, gecko, "0.1.130", false, true) }
        rejected { ApkIntegrity.requireSelection(select("v0.1.131", standard), gecko, "0.1.130", false, false) }
        for (code in listOf(130L, 132L, 133L)) {
            rejected { ApkIntegrity.requireVariant(release, "gecko", code, "0.1.130", 130L) }
        }
        for (id in listOf(null, "standard", "other")) {
            rejected { ApkIntegrity.requireVariant(release, id, 131L, "0.1.130", 130L) }
        }
    }

    @Test fun devEqualCodeStillNeedsANewerDevVersionAndTheRightChannel() {
        val release = select("v0.1.130-dev.52", gecko)
        ApkIntegrity.requireSelection(release, gecko, "0.1.130-dev.51", true, false)
        ApkIntegrity.requireVariant(release, "gecko", 131L, "0.1.130-dev.51", 131L)
        rejected { ApkIntegrity.requireSelection(release, gecko, "0.1.130-dev.52", true, false) }
        rejected { ApkIntegrity.requireSelection(release, gecko, "0.1.130-dev.53", true, false) }
        rejected { ApkIntegrity.requireVariant(release, "gecko", 131L, "0.1.129-dev.53", 131L) }
    }
}
