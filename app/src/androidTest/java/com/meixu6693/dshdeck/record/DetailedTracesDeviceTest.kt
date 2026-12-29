package com.meixu6693.dshdeck.record

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.run.record.RunEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetailedTracesDeviceTest {
    // Never change the user's recording preference, prune real traces or stop a live recording.
    private fun isolated(block: (Context) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = Files.createTempDirectory(app.cacheDir.toPath(), "trace-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = folder
            override fun getSharedPreferences(name: String, mode: Int) =
                app.getSharedPreferences(folder.name, mode)
        }
        try {
            block(context)
        } finally {
            app.deleteSharedPreferences(folder.name)
            folder.deleteRecursively()
        }
    }

    @Test fun releaseIgnoresAPreviouslyEnabledRecordingPreference() {
        Assume.assumeFalse(DetailedTraces.supportedBuild)
        isolated { context ->
            context.getSharedPreferences("trace_settings", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
            val traces = DetailedTraces(context)
            assertFalse(traces.enabled)
            assertNull(traces.ticket())
            assertNull(traces.start(null, "release-check"))
        }
    }

    @Test fun disablingStopsRecordingAndInvalidatesOutstandingTickets() {
        Assume.assumeTrue(DetailedTraces.supportedBuild)
        isolated { context ->
            val traces = DetailedTraces(context)
            traces.setLimitMiB(37)
            traces.setEnabled(true)
            assertEquals(37, DetailedTraces(context).limitMiB)
            val ticket = checkNotNull(traces.ticket())
            val trace = checkNotNull(traces.start(ticket, "first"))
            trace.event(RunEvent.ToolResult(2, 1, "phone_list_apps", """{"ok":true,"data":"TRACE_FIXTURE"}""", null, null))
            traces.setEnabled(false)
            assertFalse(traces.store.recording("first"))
            assertNull(traces.ticket())
            val archive = checkNotNull(traces.store.archive("first"))
            assertEquals("partial", archive.rows().first().status)
            val bytes = ByteArrayOutputStream().also { archive.save(it, false) }.toByteArray()
            assertTrue(bytes.isNotEmpty() && "TRACE_FIXTURE" !in bytes.decodeToString())

            traces.setEnabled(true)
            assertNull(traces.start(ticket, "stale"))
            val next = checkNotNull(traces.start(traces.ticket(), "next"))
            traces.store.finish(next)
        }
    }
}
