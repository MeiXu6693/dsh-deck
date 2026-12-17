package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertNull
import org.junit.Test

class AndroidUseWindowTest {
    @Test
    fun missingScreenOrApplicationFailsClosed() {
        assertNull(AndroidUseWindow.read(null, PhoneApp("com.example.probe", 0), 1))
        assertNull(AndroidUseWindow.read(null, null, 1))
    }
}
