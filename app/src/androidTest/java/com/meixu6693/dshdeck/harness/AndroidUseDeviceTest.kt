package com.meixu6693.dshdeck.harness

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidUseDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    @org.junit.Before
    fun requireDevPackage() {
        assertEquals("com.meixu6693.dshdeck.dev", target.packageName)
        assertEquals(target.packageName + ".test", instrumentation.context.packageName)
    }

    @Test
    fun controlledProbePageMarksAfterButtonClick() {
        val context = instrumentation.context
        val automation = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val component = context.packageName + "/" + HarnessScreenProbeActivity::class.java.name
        val started = automation.executeShellCommand("am start -W -n $component")
            .let { java.io.FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() } }
        assertTrue("probe page did not start: $started", "Status: ok" in started || "Complete" in started)
        try {
            val ready = awaitNode(automation) { node ->
                node.packageName?.toString() == context.packageName && node.isVisibleToUser && node.text?.toString() == "Harness probe ready"
            }
            assertNotNull("probe page did not render", ready)
            val button = awaitNode(automation) { node ->
                node.packageName?.toString() == context.packageName && node.isVisibleToUser && node.text?.toString()?.equals("Mark probe", ignoreCase = true) == true
            }
            assertNotNull("Mark probe button missing", button)
            val clicked = button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            assertTrue("Mark probe button was not clickable", clicked)
            val marked = awaitNode(automation) { node ->
                node.packageName?.toString() == context.packageName && node.isVisibleToUser && node.text?.toString() == "Harness probe marked"
            }
            assertNotNull("probe page did not update after Mark probe", marked)
        } finally {
            runCatching { automation.executeShellCommand("am force-stop ${context.packageName}")?.close() }
        }
    }

    private fun awaitNode(
        automation: android.app.UiAutomation,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        do {
            val root = automation.rootInActiveWindow
            if (root != null) find(root, predicate, 0)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun find(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 40) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            find(node.getChild(i), predicate, depth + 1)?.let { return it }
        }
        return null
    }
}
