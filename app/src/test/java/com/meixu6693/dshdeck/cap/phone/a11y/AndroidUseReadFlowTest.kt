package com.meixu6693.dshdeck.cap.phone.a11y

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.AndroidUseWindowGate
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneReadTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the real admission -> target binding -> scoped windows -> finish
 * checks for the Android Use read path without Android framework instances.
 */
class AndroidUseReadFlowTest {
    private val expected = AndroidUseMetadata(
        packageName = "com.example.probe", user = 0, displayId = 62, generation = 10,
        windowId = "display:62:user:0:window:1",
        displayWidth = 1080, displayHeight = 2400,
        bounds = AndroidUseBounds(0, 0, 1080, 2400),
        displayInstance = "display:62:gen:10",
    )
    private val current = expected.copy(
        generation = 11,
        windowId = "display:62:user:0:window:2",
    )
    private fun candidate(id: Int, pkg: String? = current.packageName, bounds: AndroidUseBounds? = current.bounds, focused: Boolean = true) =
        AndroidUseWindows.Candidate(id, pkg, 1, bounds, focused = focused)

    @Test
    fun listElementsUsesVerifiedCurrentTargetAndRejectsOldOrNextWindow() {
        val admission = PhoneCallAdmission(
            "u.turn", { true }, expectedAndroidUse = expected,
            androidUse = true, cuaApplicationId = "a".repeat(64),
        )
        assertNull(AndroidUseWindowGate.expectedError(
            "phone_list_elements", current.packageName, current.user, expected, current,
        ))
        val fixed = AndroidUseWindowGate.readTarget(admission, PhoneReadTarget(admission, current))
        assertEquals(current, fixed)

        val windows = listOf(candidate(2))
        val first = AndroidUseWindows.readScopeCandidates(windows, fixed!!, current.displayId, current.displayWidth, current.displayHeight)
        assertTrue("$first", first is AndroidUseWindows.ReadScope.Ok)
        assertEquals(listOf(2), (first as AndroidUseWindows.ReadScope.Ok).windowIds)

        // Using the old expected window A here would silently hide the new B.
        val old = AndroidUseWindows.readScopeCandidates(windows, expected, current.displayId, current.displayWidth, current.displayHeight)
        assertTrue("$old", old is AndroidUseWindows.ReadScope.Refused)
        assertEquals("phone_screen_changed", (old as AndroidUseWindows.ReadScope.Refused).code)

        // Even when the new window has identical text/bounds, B -> C is refused.
        val next = listOf(candidate(3))
        val post = AndroidUseWindows.readScopeCandidates(next, current, current.displayId, current.displayWidth, current.displayHeight)
        assertTrue("$post", post is AndroidUseWindows.ReadScope.Refused)
        assertEquals("phone_screen_changed", (post as AndroidUseWindows.ReadScope.Refused).code)
        assertEquals(
            "phone_screen_changed",
            AndroidUseWindowGate.observationCompletionError(
                current, current.copy(windowId = "display:62:user:0:window:3"),
            ),
        )
        assertNull(AndroidUseWindowGate.observationCompletionError(current, current))
    }

    @Test
    fun newGenerationWithChangedBoundsIsScopedToItsVerifiedWindow() {
        val moved = current.copy(
            generation = 12,
            windowId = "display:62:user:0:window:3",
            bounds = AndroidUseBounds(0, 0, 1000, 2000),
        )
        assertNull(AndroidUseWindowGate.expectedError(
            "phone_list_elements", moved.packageName, moved.user, expected, moved,
        ))
        val windows = listOf(candidate(3, bounds = moved.bounds))
        val scope = AndroidUseWindows.readScopeCandidates(windows, moved, 62, 1080, 2400)
        assertTrue("$scope", scope is AndroidUseWindows.ReadScope.Ok)
        assertEquals(moved.bounds, (scope as AndroidUseWindows.ReadScope.Ok).target.bounds)
        assertEquals(listOf(3), scope.windowIds)
    }

    @Test
    fun readScopeRefusesWrongPackageScreenBoundsAndMissingWindow() {
        fun code(scope: AndroidUseWindows.ReadScope) = (scope as AndroidUseWindows.ReadScope.Refused).code
        assertEquals("phone_target_changed", code(AndroidUseWindows.readScopeCandidates(
            listOf(candidate(2, pkg = "com.other")), current, 62, 1080, 2400,
        )))
        assertEquals("phone_screen_changed", code(AndroidUseWindows.readScopeCandidates(
            listOf(candidate(2)), current, 63, 1080, 2400,
        )))
        assertEquals("phone_screen_changed", code(AndroidUseWindows.readScopeCandidates(
            listOf(candidate(2, bounds = AndroidUseBounds(0, 0, 100, 100))), current, 62, 1080, 2400,
        )))
        assertEquals("phone_screen_changed", code(AndroidUseWindows.readScopeCandidates(
            emptyList(), current, 62, 1080, 2400,
        )))
    }

    @Test
    fun manualReturnCombinedWithWindowSwitchUsesCurrentTargetButKeepsInputStrict() {
        val admission = PhoneCallAdmission(
            "u.turn", { true }, expectedAndroidUse = expected,
            androidUse = true, cuaApplicationId = "a".repeat(64),
        )
        // listWindows after manual return still carries expected A, which only
        // admits the read; the frozen current B is the sole capture target.
        assertNull(AndroidUseWindowGate.expectedError(
            "phone_list_elements", current.packageName, current.user, expected, current,
        ))
        val target = AndroidUseWindowGate.readTarget(admission, PhoneReadTarget(admission, current))
        val scope = AndroidUseWindows.readScopeCandidates(
            listOf(candidate(2)), target!!, current.displayId, current.displayWidth, current.displayHeight,
        )
        assertTrue("$scope", scope is AndroidUseWindows.ReadScope.Ok)
        // Input keeps the strict expected-window check; a read-only screenshot
        // may follow the same app's newer window.
        assertEquals("phone_screen_changed", AndroidUseWindowGate.expectedError(
            "phone_tap", current.packageName, current.user, expected, current,
        ))
        assertEquals(null, AndroidUseWindowGate.expectedError(
            "phone_screenshot", current.packageName, current.user, expected, current,
        ))
    }

    @Test fun singleRootlessWindowNeedsExactDeviceBinding() {
        fun scope(vararg candidates: AndroidUseWindows.Candidate) =
            AndroidUseWindows.readScopeCandidates(candidates.toList(), current, 62, 1080, 2400)
        val single = candidate(2, pkg = null)
        assertTrue(scope(single) is AndroidUseWindows.ReadScope.Ok)
        assertTrue(scope(single.copy(id = 3)) is AndroidUseWindows.ReadScope.Refused)
        assertTrue(scope(single, candidate(1)) is AndroidUseWindows.ReadScope.Refused)
        assertTrue(scope(single.copy(bounds = null)) is AndroidUseWindows.ReadScope.Refused)
    }
}
