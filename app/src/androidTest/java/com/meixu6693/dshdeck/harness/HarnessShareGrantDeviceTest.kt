package com.meixu6693.dshdeck.harness

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.DevRuntimeTest
import com.meixu6693.dshdeck.share.ShareIntake
import com.meixu6693.dshdeck.share.ShareEntryActivity
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in test. The sender is a different UID. No model, UI text matching or persistent grant. */
@RunWith(AndroidJUnit4::class)
class HarnessShareGrantDeviceTest : DevRuntimeTest() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun sendMultipleKeepsTextAndBothGrantedDocuments() = verifyShare(view = false)

    @Test fun openWithImportsTheGrantedDocument() = verifyShare(view = true)

    private fun verifyShare(view: Boolean) {
        check(!ShareIntake.hasPending()) { "Finish the current share first" }
        val key = UUID.randomUUID().toString().replace("-", "")
        fun send(cleanup: Boolean) {
            val from = "${instrumentation.context.packageName}/${ShareGrantProbeActivity::class.java.name}"
            val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val result = automation.executeShellCommand(
                "am start -W -n $from --es fixture $key --ez view $view --ez cleanup $cleanup",
            )
            val outcome = ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText() }
            assertTrue(outcome, "Status: ok" in outcome)
        }
        var token: String? = null
        try {
            send(false)
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (!ShareIntake.hasPending() && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED).filterIsInstance<ShareEntryActivity>().singleOrNull()
                    val staged = activity?.reviewBatch
                    if (staged?.manifest?.contains(key) == true) {
                        assertNull(ShareIntake.pendingJson())
                        ShareIntake.confirm(staged, "new")
                        activity?.finish()
                    }
                }
                SystemClock.sleep(100)
            }
            val received = checkNotNull(ShareIntake.pendingJson())
            check(key in received) { "Unexpected share, leaving it untouched" }
            val batch = Json.parseToJsonElement(received).jsonObject
            val id = batch.getValue("token").jsonPrimitive.content
            token = id
            assertEquals(if (view) "" else "Fixture $key", batch.getValue("text").jsonPrimitive.content)
            assertTrue(batch.getValue("failures").jsonArray.isEmpty())
            val files = batch.getValue("files").jsonArray
            val suffixes = if (view) listOf("one") else listOf("one", "two")
            assertEquals(suffixes.size, files.size)
            send(true)
            for ((index, suffix) in suffixes.withIndex()) {
                val marker = "report-$key-$suffix.data"
                val entry = files[index].jsonObject
                assertEquals(marker, entry.getValue("name").jsonPrimitive.content)
                val size = entry.getValue("bytes").jsonPrimitive.long
                assertEquals(ShareGrantProbeProvider.SIZE, size)
                for (offset in listOf(0L, size - marker.length)) {
                    val chunk = checkNotNull(ShareIntake.readChunk(id, index, offset, marker.length))
                    assertEquals(marker, Base64.decode(chunk, Base64.NO_WRAP).decodeToString())
                }
            }
        } finally {
            token?.let { ShareIntake.finish(it, true) }
            send(true)
        }
    }
}
