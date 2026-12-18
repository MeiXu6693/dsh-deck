package com.meixu6693.dshdeck.cap.phone.a11y

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.TargetPolicy
import com.meixu6693.dshdeck.core.screen.uistate.ElementLocator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidUseTargetVerifierTest {
    private fun decision(
        authorized: Boolean = true,
        sameScope: Boolean = true,
        stable: Boolean = true,
        usable: Boolean = true,
        unoccluded: Boolean = true,
        sameMeaning: Boolean = true,
        unique: Boolean = true,
        sameContainer: Boolean = true,
        samePoint: Boolean = true,
        editable: Boolean = true,
        basis: TargetPolicy.Basis = TargetPolicy.Basis.FRESH,
        action: TargetPolicy.Action = TargetPolicy.Action.ELEMENT,
    ) = targetDecision(
        authorized, sameScope, stable, usable, unoccluded, sameMeaning, unique,
        sameContainer, samePoint, editable, basis, action,
    )

    @Test
    fun `device verifier maps live facts through TargetPolicy`() {
        assertEquals(TargetPolicy.Decision.CONTINUE, decision())
        assertEquals(
            TargetPolicy.Decision.CONTINUE,
            decision(basis = TargetPolicy.Basis.AFTER_SCROLL, action = TargetPolicy.Action.SCROLL),
        )
        assertEquals(
            TargetPolicy.Decision.OBSERVE,
            decision(basis = TargetPolicy.Basis.AFTER_SCROLL, action = TargetPolicy.Action.COORDINATE),
        )
        assertEquals(
            TargetPolicy.Decision.STOP,
            decision(authorized = false),
        )
        assertEquals(
            TargetPolicy.Decision.STOP,
            decision(sameScope = false),
        )
        assertEquals(
            TargetPolicy.Decision.STOP,
            decision(basis = TargetPolicy.Basis.UNCERTAIN),
        )
        assertEquals(
            TargetPolicy.Decision.OBSERVE,
            decision(action = TargetPolicy.Action.COORDINATE, samePoint = false),
        )
        assertEquals(
            TargetPolicy.Decision.OBSERVE,
            decision(action = TargetPolicy.Action.SET_VALUE, editable = false),
        )
        assertEquals(
            TargetPolicy.Decision.OBSERVE,
            decision(action = TargetPolicy.Action.SCROLL, sameContainer = false),
        )
        assertEquals(
            TargetPolicy.Decision.OBSERVE,
            decision(unoccluded = false),
        )
    }

    @Test
    fun `device verifier failure codes preserve authorization scope and uncertainty distinctions`() {
        assertEquals(
            "phone_permission_changed",
            targetFailureCode(
                authorized = false, sameScope = true, scopeCode = null,
                basis = TargetPolicy.Basis.FRESH, decision = TargetPolicy.Decision.STOP,
                action = TargetPolicy.Action.ELEMENT, sameMeaning = true, unique = true,
                stable = true, usable = true, sameContainer = true, samePoint = true, editable = true,
            ),
        )
        assertEquals(
            "phone_target_changed",
            targetFailureCode(
                authorized = true, sameScope = false, scopeCode = "phone_target_changed",
                basis = TargetPolicy.Basis.FRESH, decision = TargetPolicy.Decision.STOP,
                action = TargetPolicy.Action.ELEMENT, sameMeaning = true, unique = true,
                stable = true, usable = true, sameContainer = true, samePoint = true, editable = true,
            ),
        )
        assertEquals(
            "phone_screen_changed",
            targetFailureCode(
                authorized = true, sameScope = false, scopeCode = "phone_screen_changed",
                basis = TargetPolicy.Basis.FRESH, decision = TargetPolicy.Decision.STOP,
                action = TargetPolicy.Action.SCROLL, sameMeaning = true, unique = true,
                stable = true, usable = true, sameContainer = true, samePoint = true, editable = true,
            ),
        )
        assertEquals(
            "phone_execution_unconfirmed",
            targetFailureCode(
                authorized = true, sameScope = true, scopeCode = null,
                basis = TargetPolicy.Basis.UNCERTAIN, decision = TargetPolicy.Decision.STOP,
                action = TargetPolicy.Action.SCROLL, sameMeaning = true, unique = true,
                stable = true, usable = true, sameContainer = true, samePoint = true, editable = true,
            ),
        )
        assertEquals(
            "ref_expired",
            targetFailureCode(
                authorized = true, sameScope = true, scopeCode = null,
                basis = TargetPolicy.Basis.FRESH, decision = TargetPolicy.Decision.OBSERVE,
                action = TargetPolicy.Action.COORDINATE, sameMeaning = false, unique = true,
                stable = true, usable = true, sameContainer = true, samePoint = false, editable = true,
            ),
        )
    }
    @Test
    fun `double splits element and coordinate sources and rejects missing evidence`() {
        assertEquals("element", targetRequestSource(TargetPolicy.Action.DOUBLE, "@e1", "snap-1", null, null))
        assertEquals("coordinate", targetRequestSource(TargetPolicy.Action.DOUBLE, null, null, 10, 20))
        assertNull(targetRequestSource(TargetPolicy.Action.DOUBLE, null, null, 10, null))
        assertNull(targetRequestSource(TargetPolicy.Action.DOUBLE, "@e1", null, null, null))
        assertEquals("element", targetRequestSource(TargetPolicy.Action.ELEMENT, "@e1", "snap-1", 10, 20))
        assertNull(targetRequestSource(TargetPolicy.Action.ELEMENT, null, null, 10, 20))
        assertEquals("coordinate", targetRequestSource(TargetPolicy.Action.COORDINATE, "@e1", "snap-1", 10, 20))
        assertNull(targetRequestSource(TargetPolicy.Action.COORDINATE, null, null, null, 20))
        assertEquals("container", targetRequestSource(TargetPolicy.Action.SCROLL, null, null, null, null))
        assertEquals("none", targetRequestSource(TargetPolicy.Action.BACK, null, null, null, null))
    }

    @Test
    fun `target semantics rejects price quantity selection and object context changes`() {
        val original = ElementLocator("Button", "购买", "com.example:id/buy", 100, 200, "商品A")
        val same = original.copy(centerX = 120, centerY = 300)
        assertTrue(sameTargetSemantics(original, "true,false,false,false,false", "商品A\u001f¥10", same, "true,false,false,false,false", "商品A\u001f¥10"))
        assertFalse(sameTargetSemantics(original, "true,false,false,false,false", "商品A\u001f¥10", same, "true,false,false,false,false", "商品A\u001f¥12"))
        assertFalse(sameTargetSemantics(original.copy(name = "3 件"), "true,false,false,false,false", "", same.copy(name = "4 件"), "true,false,false,false,false", ""))
        assertFalse(sameTargetSemantics(original, "true,false,false,false,false", "商品A\u001f¥10", same, "true,true,false,false,false", "商品A\u001f¥10"))
        val countdown = original.copy(name = "跳过 3", resourceId = null)
        val countdownNow = countdown.copy(name = "跳过 2")
        assertTrue(sameTargetSemantics(countdown, "true,false,false,false,false", "", countdownNow, "true,false,false,false,false", ""))
        assertFalse(sameTargetSemantics(original, "true,false,false,false,false", "商品A\u001f¥10", original.copy(resourceId = "com.example:id/other"), "true,false,false,false,false", "商品A\u001f¥10"))
        assertFalse(sameTargetSemantics(original.copy(name = ""), "", "", original.copy(name = "", resourceId = null), "", ""))
    }
    @Test
    fun `scroll basis requires original container evidence and rejects stale prior evidence`() {
        assertTrue(scrollContainerBasisAllows(TargetPolicy.Basis.FRESH, "k1", "k1", null, false, false))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.FRESH, "k1", "k2", null, false, false))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.FRESH, null, "k1", null, false, false))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_SCROLL, "k1", "k1", null, false, false))
        assertTrue(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_SCROLL, "k1", "k1", "k1", true, false))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_SCROLL, "k1", "k1", "k2", true, false))
        assertTrue(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_ELEMENT, "k1", "k1", null, false, false))
        assertTrue(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_ELEMENT, "k1", "k1", "k1", true, false))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_ELEMENT, "k1", "k1", "k1", false, true))
        assertFalse(scrollContainerBasisAllows(TargetPolicy.Basis.AFTER_ELEMENT, "k1", "k1", "k2", true, false))
    }
    @Test
    fun `policy decision dispatch attempt and target event counts stay separate`() {
        val metadata = AndroidUseMetadata(
            "com.example.probe", 0, 2, 1, "win-1", 1080, 1920, AndroidUseBounds(0, 0, 1080, 1920),
        )
        val double = TargetValidationContext(metadata, TargetPolicy.Basis.FRESH, TargetPolicy.Action.DOUBLE)
        double.policyDecision = TargetPolicy.Decision.CONTINUE
        assertNull(double.observedEffect)
        assertEquals(0, double.dispatchAttempts)
        assertEquals(0, double.targetEvents)
        TargetActionTrace.attempt(double, "double_tap")
        TargetActionTrace.event(double, "double_tap", 2)
        assertEquals(1, double.dispatchAttempts)
        assertEquals(2, double.targetEvents)

        val rejectedAfterVerify = TargetValidationContext(
            metadata, TargetPolicy.Basis.FRESH, TargetPolicy.Action.COORDINATE,
        )
        rejectedAfterVerify.policyDecision = TargetPolicy.Decision.CONTINUE
        rejectVerifiedDispatch(rejectedAfterVerify, "recheck_rejected")
        assertEquals(0, rejectedAfterVerify.dispatchAttempts)
        assertEquals(0, rejectedAfterVerify.targetEvents)
        assertEquals(TargetPolicy.Effect.UNKNOWN, rejectedAfterVerify.observedEffect)
    }

    @Test
    fun `target effect rejects countdown and progress only changes but accepts target or container evidence`() {
        assertEquals(TargetPolicy.Effect.NO_PROGRESS,
            classifyTargetEffect(TargetPolicy.Action.SCROLL, false, false, true, true))
        assertEquals(TargetPolicy.Effect.NO_PROGRESS,
            classifyTargetEffect(TargetPolicy.Action.ELEMENT, false, false, true, true))
        assertEquals(TargetPolicy.Effect.CONFIRMED,
            classifyTargetEffect(TargetPolicy.Action.SCROLL, false, true, true, true))
        assertEquals(TargetPolicy.Effect.CONFIRMED,
            classifyTargetEffect(TargetPolicy.Action.ELEMENT, true, false, true, true))
        assertEquals(TargetPolicy.Effect.CONFIRMED,
            classifyTargetEffect(TargetPolicy.Action.ELEMENT, false, true, true, true))
        assertEquals(TargetPolicy.Effect.NO_PROGRESS,
            classifyTargetEffect(TargetPolicy.Action.SCROLL, false, false, false, true))
        assertEquals(TargetPolicy.Effect.UNKNOWN,
            classifyTargetEffect(TargetPolicy.Action.ELEMENT, false, false, true, false))
    }

    @Test
    fun `dynamic countdown and loading nodes are excluded from target effect evidence`() {
        assertTrue(isDynamicNoise("android.widget.ProgressBar", null, null))
        assertTrue(isDynamicNoise("android.widget.TextView", "00:12", null))
        assertTrue(isDynamicNoise("android.widget.TextView", "跳过 3", null))
        assertTrue(isDynamicNoise("android.widget.TextView", "加载中", null))
        assertTrue(isDynamicNoise("android.view.View", null, "progress"))
        assertFalse(isDynamicNoise("android.widget.TextView", "商品A", null))
        assertFalse(isDynamicNoise("android.widget.Button", "购买", "购买"))
        assertFalse(isDynamicNoise("android.widget.TextView", "¥10", null))
    }

}
