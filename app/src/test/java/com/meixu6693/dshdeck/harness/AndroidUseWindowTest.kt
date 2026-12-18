package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidUseWindows.Candidate
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidUseWindowTest {
    @Test
    fun missingScreenOrApplicationFailsClosed() {
        assertNull(AndroidUseWindow.read(null, PhoneApp("com.example.probe", 0), 1))
        assertNull(AndroidUseWindow.read(null, null, 1))
    }

    private val page = Candidate(32770, "app", 1, AndroidUseBounds(0, 0, 1080, 2400), focused = true)
    private val bubble = Candidate(32772, "app", 3, AndroidUseBounds(857, 1800, 223, 242))

    private fun choose(vararg windows: Candidate) =
        AndroidUseWindows.choose(windows.toList(), "app", 1080, 2400)

    @Test fun expandedAndCollapsedEdgeWidgetShareThePageAndItsCoordinates() {
        val folded = bubble.copy(bounds = AndroidUseBounds(994, 1800, 86, 242), active = true)
        for (widget in listOf(bubble, folded)) {
            val scope = checkNotNull(choose(widget, page))
            assertEquals(page, scope.target)
            assertEquals(listOf(widget.id, page.id), scope.windowIds)
        }
        assertEquals(page, choose(page)?.target)
    }

    @Test fun dialogsTakePriorityAndExcludeUnderlyingReferences() {
        for (dialog in listOf(
            bubble.copy(focused = true),
            bubble.copy(bounds = AndroidUseBounds(400, 900, 223, 242)),
            bubble.copy(bounds = AndroidUseBounds(0, 1800, 1080, 600)),
            bubble.copy(bounds = AndroidUseBounds(0, 0, 300, 1900)),
        )) {
            val scope = checkNotNull(choose(dialog, page))
            assertEquals(dialog, scope.target)
            assertEquals(listOf(dialog.id), scope.windowIds)
        }
    }

    @Test fun neverSkipAnUnverifiedWindowOrInterveningDialog() {
        assertNull(choose(bubble.copy(packageName = "other"), page))
        assertNull(choose(bubble.copy(packageName = null), page))
        assertNull(choose(bubble.copy(bounds = null), page))
        assertNull(choose())
        val modal = page.copy(id = 2, layer = 2, bounds = AndroidUseBounds(90, 750, 900, 600))
        assertEquals(bubble, choose(bubble, modal, page)?.target)
        assertEquals(bubble, choose(bubble, page.copy(packageName = "other"))?.target)
        assertEquals(bubble, choose(bubble, page.copy(focused = false))?.target)
        assertEquals(bubble, choose(bubble)?.target)
    }
}
