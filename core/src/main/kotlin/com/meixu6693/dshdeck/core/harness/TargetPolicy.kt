package com.meixu6693.dshdeck.core.harness

/** This is an additional veto, never an authority to send input. All facts come from the device. */
object TargetPolicy {
    enum class Action { ELEMENT, COORDINATE, DOUBLE, SCROLL, SET_VALUE, BACK }
    enum class Basis { FRESH, AFTER_SCROLL, AFTER_ELEMENT, NONE, UNCERTAIN }
    enum class Decision { CONTINUE, OBSERVE, STOP }
    enum class Effect { CONFIRMED, NO_PROGRESS, UNKNOWN, SCOPE_CHANGED }

    data class Facts(
        val authorized: Boolean,
        val sameScope: Boolean,
        val stable: Boolean,
        val usable: Boolean,
        val unoccluded: Boolean,
        val sameMeaning: Boolean,
        val unique: Boolean,
        val sameContainer: Boolean,
        val samePoint: Boolean,
        val editable: Boolean,
    )

    fun check(basis: Basis, action: Action, facts: Facts): Decision = with(facts) {
        when {
            !authorized || !sameScope || basis == Basis.UNCERTAIN -> Decision.STOP
            basis == Basis.NONE -> Decision.OBSERVE
            basis != Basis.FRESH && action != Action.SCROLL &&
                !(basis == Basis.AFTER_SCROLL && action == Action.ELEMENT) -> Decision.OBSERVE
            !stable || !usable || !unoccluded || !sameMeaning || !unique -> Decision.OBSERVE
            action == Action.SCROLL && !sameContainer -> Decision.OBSERVE
            (action == Action.COORDINATE || action == Action.DOUBLE) && !samePoint -> Decision.OBSERVE
            action == Action.SET_VALUE && !editable -> Decision.OBSERVE
            else -> Decision.CONTINUE
        }
    }

    fun after(action: Action, effect: Effect): Basis = when {
        effect == Effect.UNKNOWN -> Basis.UNCERTAIN
        effect != Effect.CONFIRMED -> Basis.NONE
        action == Action.SCROLL -> Basis.AFTER_SCROLL
        action == Action.ELEMENT -> Basis.AFTER_ELEMENT
        else -> Basis.NONE
    }
}
