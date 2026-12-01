package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class DeckGuestPathsTest {
    private val mounts = listOf(
        DeckMount("/opt/deck-harness", File("/data/app/files/harness")),
        DeckMount("/opt/deck-config", File("/data/app/cache/config")),
        DeckMount("/workspace", File("/data/app/files/workspace/proj")),
    )

    @Test
    fun `exact mount resolves to host root`() {
        assertEquals("/data/app/files/harness", DeckGuestPaths.translate("/opt/deck-harness", mounts))
    }

    @Test
    fun `nested path keeps its suffix`() {
        assertEquals(
            "/data/app/files/harness/bin/node",
            DeckGuestPaths.translate("/opt/deck-harness/bin/node", mounts),
        )
    }

    @Test
    fun `longest prefix wins`() {
        val withOverlap = mounts + DeckMount("/opt", File("/system/opt"))
        assertEquals(
            "/data/app/cache/config/deck-web.yml",
            DeckGuestPaths.translate("/opt/deck-config/deck-web.yml", withOverlap),
        )
    }

    @Test
    fun `outside every mount is null`() {
        assertNull(DeckGuestPaths.translate("/system/bin/sh", mounts))
        assertNull(DeckGuestPaths.translate("relative/path", mounts))
    }

    @Test
    fun `argv keeps relative args and translates absolute ones`() {
        assertEquals(
            listOf("/data/app/files/harness/bin/rg", "--version"),
            DeckGuestPaths.translateArgv(listOf("/opt/deck-harness/bin/rg", "--version"), mounts),
        )
    }

    @Test
    fun `argv refuses an unmappable absolute path`() {
        assertNull(DeckGuestPaths.translateArgv(listOf("/usr/bin/rg", "x"), mounts))
    }
}
