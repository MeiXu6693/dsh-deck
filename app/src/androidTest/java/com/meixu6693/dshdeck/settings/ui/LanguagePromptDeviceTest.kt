package com.meixu6693.dshdeck.settings.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanguagePromptDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @Test fun confirmsLanguageAfterSearchingInTheProductionDialog() {
        val preferences = listOf(
            Triple("onboarding", "model_setup_done", true),
            Triple("phone_setup", "guide_seen", true),
            Triple("app_language", "language_prompted", false),
        )
        val saved = preferences.map { (file, key, _) ->
            context.getSharedPreferences(file, Context.MODE_PRIVATE).let {
                if (it.contains(key)) it.getBoolean(key, false) else null
            }
        }
        val existingLanguage = AppLanguage.current(context)
        val service = automation.serviceInfo
        automation.serviceInfo = service.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        try {
            preferences.forEach { (file, key, value) ->
                assertTrue(context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putBoolean(key, value).commit())
            }
            val activity = "${context.packageName}/${MainActivity::class.java.name}"
            assertTrue("Status: ok" in shell("am start -W -n $activity"))
            await { findAppNode(::isConfirm) }
            val search = await { findAppNode { it.className == "android.widget.EditText" && it.isVisibleToUser } }
            tap(search)
            val query = existingLanguage.tag ?: "system"
            shell("input text $query")
            await { findAppNode { it.isFocused && it.className == "android.widget.EditText" && it.text?.toString() == query } }
            val confirmation = awaitStableConfirmation()
            shell("input tap ${confirmation.centerX()} ${confirmation.centerY()}")
            await { Unit.takeIf { AppLanguage.hasPrompted(context) && findAppNode(::isConfirm) == null } }
            assertEquals(existingLanguage, AppLanguage.current(context))
        } finally {
            preferences.forEachIndexed { index, (file, key, _) ->
                context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().apply {
                    saved[index]?.let { putBoolean(key, it) } ?: remove(key)
                }.commit()
            }
        }
    }

    private fun isConfirm(node: AccessibilityNodeInfo): Boolean =
        node.isVisibleToUser && node.text?.toString() in setOf("确定", "Confirm")

    private fun findAppNode(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.packageName?.toString() == context.packageName && matches(node)) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> find(child)?.let { return it } }
            }
            return null
        }
        for (window in automation.windows) {
            window.root?.let { find(it)?.let { result -> return result } }
        }
        return automation.rootInActiveWindow?.let(::find)
    }

    private fun awaitStableConfirmation(): Rect {
        var previous: Rect? = null
        var movedAt = SystemClock.elapsedRealtime()
        return await {
            val confirmation = findAppNode(::isConfirm) ?: return@await null
            val bounds = Rect().also(confirmation::getBoundsInScreen)
            val now = SystemClock.elapsedRealtime()
            if (bounds != previous) {
                previous = bounds
                movedAt = now
            }
            bounds.takeIf { !it.isEmpty && now - movedAt >= 300 }
        }
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        assertTrue(!bounds.isEmpty)
        shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
    }

    private fun shell(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        automation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }

    private fun <T : Any> await(read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + 12_000
        do {
            read()?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        return checkNotNull(read()) { "Timed out waiting for the language dialog state" }
    }
}
