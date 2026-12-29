package com.meixu6693.dshdeck.core

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PackagedResourcesTest {
    @Test fun guidesAndSkillsComeFromTheRunningHarness() {
        val resources = File("src/main/resources")
        for (dir in listOf("knowledge", "skills")) {
            assertFalse(dir, File(resources, dir).walkTopDown().any { it.isFile })
        }
        assertNull(javaClass.classLoader.getResource("knowledge/index.json"))
    }
}
