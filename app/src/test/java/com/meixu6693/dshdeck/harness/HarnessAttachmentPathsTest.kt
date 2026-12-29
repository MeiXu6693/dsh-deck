package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.agent.AttachmentLines
import org.junit.Assert.assertEquals
import org.junit.Test

class HarnessAttachmentPathsTest {
    @Test fun resolvesOnlyWorkspaceAttachmentsAndKeepsTheCaption() {
        val cwd = "/workspace/chat"
        val input = AttachmentLines.compose("See /workspace/inbox/notes.txt", listOf(
            "/workspace/screens/s0_a.jpg" to "1 KB", "/workspace/inbox/notes (1).txt" to "3 B",
        ))
        val output = AttachmentLines.parse(harnessAttachmentPaths(input, cwd))
        assertEquals("See /workspace/inbox/notes.txt", output.words)
        assertEquals(listOf("$cwd/screens/s0_a.jpg" to "1 KB", "$cwd/inbox/notes (1).txt" to "3 B"), output.files)
    }

    @Test fun neverRewritesTraversalOrScreenMetadata() {
        for (path in listOf("screens/token.json", "screens/other/s.jpg", "screens/../s.jpg", "inbox/../other", "other/file")) {
            val input = AttachmentLines.line("/workspace/$path", "5 B")
            assertEquals(input, harnessAttachmentPaths(input, "/workspace/chat"))
        }
    }
}
