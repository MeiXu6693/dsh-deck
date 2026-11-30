package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessPluginBootstrapTest {

    @Test
    fun stampChangesWhenTheBundledContentChanges() {
        val first = bundledStamp("0.3.0", 52, "aaaa")
        val second = bundledStamp("0.3.0", 52, "bbbb")
        assertNotEquals(first, second)
        assertTrue(first.contains("0.3.0"))
        assertTrue(first.contains("aaaa"))
    }
}
