package com.meixu6693.dshdeck.chat.ui

import com.meixu6693.dshdeck.ChineseUi
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import android.net.Uri
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.chat.AttachFilesProvider
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 对话页的附件:「＋」的回调、相册页、输入框上方待发的那一排、发出去的消息怎么画。 */
@RunWith(AndroidJUnit4::class)
class ChatAttachmentsTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** 假的图:每张都是一块 40×30 的空图,不读手机。 */
    private val images = AttachImages { _, _ -> ImageBitmap(40, 30) }

    @Test fun localPendingAttachmentOpensInFileViewerAndMissingReturnsFalse() {
        val context = compose.activity
        assertFalse(runBlocking { AttachFiles.openPending(context, "content://nonexistent.invalid/missing.txt", "missing.txt") })
        val dir = File(context.cacheDir, "attach/viewing").apply { mkdirs() }
        val file = File(dir, "pending-preview.txt").apply { writeText("pending preview body") }
        try {
            val uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), file).toString()
            compose.setContent {
                DeckTheme {
                    CompositionLocalProvider(LocalAttachImages provides images) {
                        PendingTray(listOf(PendingAttachment(uri, "pending-preview.txt", file.length())), onRemove = {})
                    }
                }
            }
            compose.onNodeWithTag("tray-file").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("pending preview body", substring = true).assertIsDisplayed()
            Espresso.pressBack()
        } finally {
            file.delete()
        }
    }

    @Test fun externalUriPendingAttachmentCopiesToViewingAndOpensInFileViewer() {
        val context = compose.activity
        val file = File(context.cacheDir, "external-pending.txt").apply { writeText("copied external body") }
        try {
            val uri = Uri.fromFile(file).toString()
            compose.setContent {
                DeckTheme {
                    CompositionLocalProvider(LocalAttachImages provides images) {
                        PendingTray(listOf(PendingAttachment(uri, "external-pending.txt", file.length())), onRemove = {})
                    }
                }
            }
            compose.onNodeWithTag("tray-file").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("viewer.text").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("copied external body", substring = true).assertIsDisplayed()
            Espresso.pressBack()
        } finally {
            file.delete()
        }
    }

    private fun bubble(text: String) = compose.setContent {
        DeckTheme {
            CompositionLocalProvider(LocalAttachImages provides images) {
                Box(Modifier.width(360.dp)) { UserBubble(text, "c-test") }
            }
        }
    }

    @Test fun sentMessageShowsPhotosFilesAndWordsButNoPaths() {
        bubble(
            "帮我看看这些\n附件:/workspace/inbox/a.jpg(1 KB)\n附件:/workspace/inbox/b.jpg(1 KB)\n" +
                "附件:/workspace/inbox/c.webp(1 KB)\n附件:/workspace/inbox/租房合同 (1).pdf(48 KB)",
        )
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(3)
        compose.onAllNodesWithTag("sent-file").assertCountEquals(1)
        compose.onNodeWithText("租房合同 (1).pdf").assertIsDisplayed()
        compose.onNodeWithText("48 KB").assertIsDisplayed()
        compose.onNodeWithText("帮我看看这些").assertIsDisplayed()
        compose.onAllNodesWithText("/workspace", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("附件:", substring = true).assertCountEquals(0)
    }

    @Test fun singlePhotoAloneHasNoWordsBubble() {
        bubble("附件:/workspace/inbox/a.jpg(1 KB)")
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(1)
        compose.onAllNodesWithText("附件", substring = true).assertCountEquals(0)
    }

    @Test fun plainMessageIsUnchanged() {
        bubble("明天早上 8 点提醒我带伞")
        compose.onNodeWithText("明天早上 8 点提醒我带伞").assertIsDisplayed()
        compose.onAllNodesWithTag("sent-photo").assertCountEquals(0)
        compose.onAllNodesWithTag("sent-file").assertCountEquals(0)
    }
}
