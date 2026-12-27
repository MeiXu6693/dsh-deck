package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class HarnessProfileTest {
    @Test fun webOwnsItsCredentialsAndListensOnAnEphemeralLoopbackPort() {
        val web = HarnessHost.Profile.Web
        val native = mapOf("NATIVE_TEST_PROVIDER" to "fixture")
        assertThrows(IllegalArgumentException::class.java) { web.environment("/runtime", true, native) }
        val webEnv = web.environment("/runtime", true, emptyMap())
        assertFalse(webEnv.containsKey("NATIVE_TEST_PROVIDER"))
        val sdk = HarnessHost.Profile.Sdk
        val sdkEnv = sdk.environment("/runtime", true, native)
        assertEquals("fixture", sdkEnv["NATIVE_TEST_PROVIDER"])
        assertFalse(sdkEnv.containsKey("DECK_WEB_COMPILE_CACHE"))
        assertFalse(sdkEnv.containsKey("DECK_WEB_STARTUP_TIMING"))
        assertEquals("/var/cache/deck-web", webEnv.getValue("DECK_WEB_COMPILE_CACHE"))
        assertEquals(com.meixu6693.dshdeck.BuildConfig.APPLICATION_ID == com.meixu6693.dshdeck.about.AppUpdateChannelRule.DEV_PACKAGE,
            webEnv.containsKey("DECK_WEB_STARTUP_TIMING"))
        assertEquals(webEnv.getValue("DSH_HOME"), sdkEnv.getValue("DSH_HOME"))
        val args = web.arguments("/runtime")
        fun option(key: String) = args[args.indexOf(key).also { require(it >= 0) } + 1]
        assertEquals("127.0.0.1", option("--host"))
        assertEquals("0", option("--port"))
        assertFalse("--host" in sdk.arguments("/runtime"))
    }

    @Test fun recoveryNeverReplacesTheUserWebProfile() {
        val id = java.util.UUID.randomUUID()
        val args = RescueProfile.arguments("/runtime", id)
        assertEquals("deck-rescue-$id", args[args.indexOf("--profile") + 1])
        assertEquals("web", args[args.indexOf("--from-default-profile") + 1])
        assertEquals("127.0.0.1", args[args.indexOf("--host") + 1])
        assertEquals("0", args[args.indexOf("--port") + 1])
        assertFalse(args.any { it.endsWith("deck-web.yml") })
    }
}
