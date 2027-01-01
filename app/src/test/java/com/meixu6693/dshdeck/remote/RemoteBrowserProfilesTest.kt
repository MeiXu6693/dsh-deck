package com.meixu6693.dshdeck.remote

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteBrowserProfilesTest {
    @Test fun onlyGeneratedNamesOfTheExpectedKindCanSelectADataDirectory() {
        val id = UUID.randomUUID()
        val site = "deck_site_$id"
        val visit = "deck_visit_$id"
        assertEquals(site, RemoteBrowserProfiles.checked(site, true))
        assertEquals(visit, RemoteBrowserProfiles.checked(visit, false))
        assertThrows(IllegalArgumentException::class.java) { RemoteBrowserProfiles.checked(site, false) }
        assertThrows(IllegalArgumentException::class.java) { RemoteBrowserProfiles.checked(visit, true) }
        for (name in listOf("", "janux", "default", "../$site", "$visit/..", "deck_site_", "$site-x")) {
            for (official in listOf(true, false)) {
                assertThrows(IllegalArgumentException::class.java) { RemoteBrowserProfiles.checked(name, official) }
            }
        }
    }
}
