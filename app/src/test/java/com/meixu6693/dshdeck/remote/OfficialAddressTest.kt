package com.meixu6693.dshdeck.remote

import java.util.UUID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialAddressTest {
    private val id = "web-" + UUID.randomUUID()

    @Test fun mountOnlyAcceptsSameHttpsPrefix() {
        val site = OfficialAddress(id, "https://host.invalid:9443/dsh/")
        assertTrue(site.allows("https://host.invalid:9443/dsh/api/pluginManager/listBundles"))
        assertTrue(site.allows("https://host.invalid:9443/dsh/?login=qr"))
        for (other in listOf("http://host.invalid:9443/dsh/", "https://host.invalid/dsh/",
            "https://host.invalid:9443/dsh-2/", "https://host.invalid:9443/dsh/../",
            "https://host.invalid:9443/dsh/%2e%2e/", "https://host.invalid:9443/dsh/%2fapi",
            "https://host.invalid:9443/not-dsh/", "https://other.invalid:9443/dsh/",
            "https://user@host.invalid:9443/dsh/", "javascript:void(0)")) {
            assertFalse(site.allows(other))
        }
    }

    @Test fun storedAddressHasNoCredentialOrFragment() {
        for (bad in listOf("http://host.invalid/", "https://remote.deck.invalid/",
            "https://host.invalid/?token=invalid", "https://host.invalid/#bad",
            "https://user@host.invalid/", "https://host.invalid/path", "https://host.invalid/%00/")) {
            assertTrue(runCatching { OfficialAddress(id, bad) }.isFailure)
        }
        assertTrue(runCatching { OfficialAddress("default", "https://host.invalid/") }.isFailure)
    }
}
