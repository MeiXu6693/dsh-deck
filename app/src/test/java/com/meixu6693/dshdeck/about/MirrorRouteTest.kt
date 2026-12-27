package com.meixu6693.dshdeck.about

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MirrorRouteTest {
    @Test fun onlyCanonicalNixArchivesHaveAlternatives() {
        val nar = "/nar/" + "a".repeat(52) + ".nar.xz"
        for (url in listOf("https://channels.nixos.org/nixpkgs-unstable/nixexprs.tar.zst",
            "https://cache.nixos.org/nix-cache-info", "https://other.invalid" + nar,
            "https://cache.nixos.org" + nar + "?extra")) {
            assertEquals(listOf(url), MirrorRoute.candidates(url, policy = MirrorRoute.Policy.NixStore))
        }
    }

    private val user = MirrorSettings(enabled = true, mirrors = listOf(UpdateMirror("a", "A", "https://a.test/")))

    @Test fun githubUsesUserMirrorsThenOfficial() {
        val url = "https://github.com/x/y/releases/download/z/f.zip"
        assertEquals(
            listOf("https://a.test/" + url, url),
            MirrorRoute.candidates(url, user, MirrorRoute.Policy.Github),
        )
    }

    @Test fun githubFallbackKeepsOfficialFirstAndAddsPresets() {
        val url = "https://github.com/x/y/releases/download/z/f.zip"
        assertEquals(
            listOf(url) + UpdateMirrors.PRESETS.map { it.prefix + url },
            MirrorRoute.candidates(url, MirrorSettings.OFF, MirrorRoute.Policy.GithubFallback),
        )
    }

    @Test fun npmSwapsRegistryHostOnly() {
        val packument = "https://registry.npmjs.org/@deepseek-ai%2Fdsh"
        assertEquals(
            listOf("https://registry.npmmirror.com/@deepseek-ai%2Fdsh", packument),
            MirrorRoute.candidates(packument, policy = MirrorRoute.Policy.Npm),
        )
        assertEquals(
            listOf("https://registry.npmmirror.com", "https://registry.npmjs.org"),
            MirrorRoute.npmRegistries(),
        )
    }

    @Test fun firstReturnsFirstSuccessAndRethrowsLastFailure() = runTest {
        val tried = mutableListOf<String>()
        val value = MirrorRoute.first(listOf("a", "b", "c")) { url ->
            tried += url
            if (url == "b") 42 else error("no " + url)
        }
        assertEquals(42, value)
        assertEquals(listOf("a", "b"), tried)

        val failure = runCatching {
            MirrorRoute.first(listOf("a", "b")) { error("fail " + it) }
        }.exceptionOrNull()
        assertEquals("fail b", failure?.message)
    }
}
