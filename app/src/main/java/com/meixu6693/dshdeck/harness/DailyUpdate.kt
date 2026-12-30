package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Phase
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Row

/** Only the outcome survives process death. Download actions always require fresh, in-memory rows. */
internal data class DailyUpdate(
    val checkedAt: Long = 0,
    val result: Result? = null,
    val completedDay: String? = null,
    val dismissedDay: String? = null,
) {
    enum class Result(val retry: Boolean = false, val offer: Boolean = false) {
        Current, Review, Available(offer = true), Failed(retry = true), Partial(retry = true, offer = true)
    }

    fun finished(rows: Collection<Row>, time: Long, today: String): DailyUpdate {
        val available = rows.any { it.phase == Phase.Available }
        val failed = rows.any { it.phase == Phase.CheckFailed || it.retryCheck }
        val outcome = when {
            failed && available -> Result.Partial
            failed -> Result.Failed
            available -> Result.Available
            rows.all { it.phase == Phase.Current } -> Result.Current
            else -> Result.Review
        }
        return copy(checkedAt = time, result = outcome, completedDay = today.takeUnless { outcome.retry })
    }

    enum class Step { Check, Offer, None }

    /** Polling a completed check must not retry failures or reopen a timed-out prompt in this visit. */
    fun next(today: String, attempted: Boolean, ready: Boolean, offered: Boolean): Step {
        val pending = result?.offer == true && dismissedDay != today
        if (!attempted && (completedDay != today || (pending && !ready))) return Step.Check
        if (pending && ready && !offered) return Step.Offer
        return Step.None
    }
}
