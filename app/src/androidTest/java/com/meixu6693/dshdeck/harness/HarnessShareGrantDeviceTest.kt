package com.meixu6693.dshdeck.harness

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.chat.AndroidSharedUriReadAccess
import com.meixu6693.dshdeck.chat.SharedDraft
import com.meixu6693.dshdeck.chat.SharedDraftImporter
import com.meixu6693.dshdeck.chat.SharedDraftStore
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HarnessShareGrantDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val app = target.applicationContext as DeckApp
    private val sender = instrumentation.context.packageName
    private val automation get() = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    @Test fun largeFilesUsePersistentGrantsOrCopiesAndReachTheSelectedProject() {
        assumeTrue(BuildConfig.HARNESS_PRODUCT)
        for (persistent in listOf(true, false)) verifyShare(persistent)
    }

    @Test fun androidSendMultipleKeepsTextAndBothGrantedDocumentsTogether() {
        assumeTrue(BuildConfig.HARNESS_PRODUCT)
        val key = UUID.randomUUID().toString().replace("-", "")
        val names = listOf("report-$key-one.data", "report-$key-two.data")
        val uris = listOf("$key-one", "$key-two").map { ShareGrantProbeProvider.uri(sender, it) }
        val text = "Share verification https://example.org/$key"
        var received: SharedDraft? = null
        try {
            launchSender(key, persistent = true, grantOnly = false)
            val confirmation = await { findShareConfirmation() }
            assertTrue("Clicking the share destination did not succeed", confirmation.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            received = await { app.sharedDrafts.readAll().firstOrNull { it.text == text } }
            assertEquals(names, received.attachments.map { it.name })
            assertEquals(uris.map { it.toString() }, received.attachments.map { app.sharedDrafts.retainedUri(it) })
            assertTrue(uris.all { AndroidSharedUriReadAccess(target.contentResolver).persisted(it.toString()) })
        } finally {
            received?.let { app.sharedDrafts.clear(it.conversationId) }
            launchSender(key, persistent = true, cleanup = true)
        }
    }

    private fun verifyShare(persistent: Boolean) {
        val key = UUID.randomUUID().toString().replace("-", "")
        val tokens = listOf("$key-one", "$key-two")
        val uris = tokens.map { ShareGrantProbeProvider.uri(sender, it) }
        val names = tokens.map { "report-$it.data" }
        val project = app.projects.create("Share ${key.take(8)}", harness = true).getOrThrow()
        val workspace = WorkspaceKey.Project(project.id)
        val dirs = SandboxDirs(target)
        var draft: SharedDraft? = null
        try {
            launchSender(key, persistent)
            val text = "Share verification https://example.org/$key"
            val prepared = runBlocking {
                SharedDraftImporter(target, app.sharedDrafts).attachments(
                    text, uris, "application/octet-stream", preserveOpaqueFiles = true, deferLargeFiles = persistent,
                )
            }
            assertEquals(emptyList<Any>(), checkNotNull(prepared).failures)
            instrumentation.runOnMainSync {
                assertTrue(app.chat.openSharedDraft(prepared.draft, projectId = project.id))
                draft = app.sharedDrafts.readAll().single { it.text == text }
            }
            if (!persistent) launchSender(key, persistent, cleanup = true)
            val received = checkNotNull(draft)
            val restored = SharedDraftStore(File(target.filesDir, "shared-drafts"), AndroidSharedUriReadAccess(target.contentResolver))
            assertEquals(received, restored.readAll().single { it.conversationId == received.conversationId })
            assertEquals("Share verification https://example.org/$key", received.text)
            assertEquals(workspace, app.workspaceResolver.resolve(received.conversationId))
            received.attachments.forEachIndexed { index, attachment ->
                assertEquals(persistent, attachment.retainedUri)
                assertEquals(persistent, AndroidSharedUriReadAccess(target.contentResolver).persisted(uris[index].toString()))
                assertEquals(!persistent, restored.attachmentFile(attachment.fileName)!!.exists())
                assertEquals(ShareGrantProbeProvider.SIZE, attachment.size)
            }
            val items = app.chat.session.sharedAttachments(received)
            val imported = runBlocking { app.chat.materializeAttachments(received.conversationId, items) }
            assertTrue(imported.rejected.isEmpty())
            assertEquals(names, imported.added.map { it.first.substringAfterLast('/') })
            for (name in names) {
                val file = dirs.workspace(workspace).resolve("inbox").resolve(name)
                assertEquals(ShareGrantProbeProvider.SIZE, file.length())
                assertArrayEquals(expectedDigest(name), digest(file))
            }
            app.sharedDrafts.clear(received.conversationId)
            assertTrue(uris.none { AndroidSharedUriReadAccess(target.contentResolver).persisted(it.toString()) })
            assertFalse(received.attachments.any { restored.attachmentFile(it.fileName)!!.exists() })
        } finally {
            draft?.let {
                app.sharedDrafts.clear(it.conversationId)
                app.conversations.setProject(it.conversationId, null)
            }
            runBlocking { dirs.deleteWorkspace(workspace) }
            app.projects.delete(project.id)
            launchSender(key, persistent, cleanup = true)
        }
    }

    private fun launchSender(key: String, persistent: Boolean, cleanup: Boolean = false, grantOnly: Boolean = true) {
        val source = "$sender/${ShareGrantProbeActivity::class.java.name}"
        val result = automation.executeShellCommand(
            "am start -W -n $source --es fixture $key --ez persist $persistent --ez grantOnly $grantOnly --ez cleanup $cleanup",
        )
        val outcome = ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader().use { it.readText() }
        assertTrue(outcome, "Status: ok" in outcome)
    }

    private fun findShareConfirmation(): AccessibilityNodeInfo? {
        val root = automation.rootInActiveWindow ?: return null
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() in setOf("加入对话", "Add to chat")) return node
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { child -> find(child)?.let { return it } }
            }
            return null
        }
        var node = find(root)
        while (node != null && !node.isClickable) node = node.parent
        return node
    }

    private fun <T : Any> await(read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + 18_000
        do {
            read()?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        return checkNotNull(read()) { "Timed out waiting for the Android share" }
    }

    private fun expectedDigest(name: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val marker = name.encodeToByteArray()
        val zeros = ByteArray(64 * 1024)
        digest.update(marker)
        var remaining = ShareGrantProbeProvider.SIZE - 2 * marker.size
        while (remaining > 0) {
            val n = minOf(remaining, zeros.size.toLong()).toInt()
            digest.update(zeros, 0, n)
            remaining -= n
        }
        digest.update(marker)
        return digest.digest()
    }

    private fun digest(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest()
    }
}
