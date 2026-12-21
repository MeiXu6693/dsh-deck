package com.meixu6693.dshdeck.about

import org.junit.Assert.assertEquals
import org.junit.Test

/** 更新候选地址的顺序:APK 用 [UpdateMirrors.candidates],首启运行环境用 [UpdateMirrors.runtimeCandidates]。 */
class UpdateMirrorsCandidatesTest {
    private val official =
        "https://github.com/MeiXu6693/dsh-deck/releases/download/harness-catalog/harness-catalog.zip"

    @Test fun apkCandidatesKeepOfficialLastAndSkipMirrorsWhenOff() {
        assertEquals(listOf(official), UpdateMirrors.candidates(official, MirrorSettings.OFF))

        val settings = MirrorSettings(enabled = true, mirrors = listOf(UpdateMirror("a", "A", "https://a.test/")))
        assertEquals(
            listOf("https://a.test/" + official, official),
            UpdateMirrors.candidates(official, settings),
        )
    }

    @Test fun runtimeCandidatesFallBackToPresetsWhenMirrorsAreOff() {
        assertEquals(
            listOf(official) + UpdateMirrors.PRESETS.map { it.prefix + official },
            UpdateMirrors.runtimeCandidates(official, MirrorSettings.OFF),
        )
    }

    @Test fun runtimeCandidatesUseUserOrderWhenMirrorsAreOn() {
        val user = listOf(
            UpdateMirror("b", "B", "https://b.test/"),
            UpdateMirror("a", "A", "https://a.test/"),
        )
        assertEquals(
            listOf("https://b.test/" + official, "https://a.test/" + official, official),
            UpdateMirrors.runtimeCandidates(official, MirrorSettings(enabled = true, mirrors = user)),
        )
    }
}
