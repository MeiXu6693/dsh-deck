package com.meixu6693.dshdeck.cap.sandbox

/** A validated real-package probe result. Invalid samples sort after valid ones in input order. */
data class AptMirrorSample(
    val mirror: String,
    val bytes: Long,
    val millis: Long,
    val valid: Boolean = true,
) {
    val isValid: Boolean get() = valid && bytes > 0 && millis >= 0
    val rate: Double get() = if (isValid) bytes * 1000.0 / maxOf(millis, 1L) else 0.0
}

enum class AptAttemptReason {
    SLOW,
    STALLED,
    NETWORK,
    INTEGRITY,
    SIGNATURE,
    INDEX,
    CONFIG,
}

/** One failed source attempt; the list position is the number of switches already used. */
data class AptAttempt(
    val mirror: String,
    val reason: AptAttemptReason,
    val elapsedMs: Long = 0,
)

sealed interface AptDecision {
    data class Try(val mirror: String, val attempt: Int) : AptDecision
    data class ContinueSlow(val mirror: String, val attempt: Int) : AptDecision
    data class Exhausted(val attempts: Int) : AptDecision
    data class BudgetExhausted(val attempts: Int) : AptDecision
}

/**
 * Pure APT mirror policy: rank validated package samples, then choose each untried
 * candidate at most once with at most three switches and a shared monotonic budget.
 */
object AptDownloadPolicy {
    const val WARMUP_MS = 10_000L
    const val WINDOW_MS = 10_000L
    const val STALL_MS = 30_000L
    const val SLOW_BYTES_PER_SECOND = 128L * 1024
    const val MAX_SWITCHES = 3
    const val MAX_ATTEMPTS = MAX_SWITCHES + 1

    fun rank(samples: List<AptMirrorSample>): List<String> {
        return samples.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<AptMirrorSample>> { it.value.isValid }
                    .thenByDescending { it.value.rate }
                    .thenBy { it.index },
            )
            .map { it.value.mirror }
            .distinct()
    }

    fun nextMirror(attempts: List<AptAttempt>, ranked: List<String>, remainingMs: Long): AptDecision {
        val uniqueRanked = ranked.filter { it.isNotBlank() }.distinct()
        if (remainingMs <= 0) return AptDecision.BudgetExhausted(attempts.size)
        if (uniqueRanked.isEmpty()) return AptDecision.Exhausted(attempts.size)

        val tried = attempts.mapTo(mutableSetOf()) { it.mirror }
        val next = uniqueRanked.firstOrNull { it !in tried }
        val last = attempts.lastOrNull()
        val atSwitchLimit = attempts.size >= MAX_ATTEMPTS
        if (next != null && !atSwitchLimit) {
            return AptDecision.Try(next, attempts.size + 1)
        }
        if (last?.reason == AptAttemptReason.SLOW) {
            return AptDecision.ContinueSlow(last.mirror, attempts.size)
        }
        return AptDecision.Exhausted(attempts.size)
    }

    fun isSlowWindow(bytes: Long, millis: Long): Boolean {
        if (millis <= 0 || bytes < 0) return false
        return bytes * 1000.0 < SLOW_BYTES_PER_SECOND * millis.toDouble()
    }

    fun isStalled(noProgressMs: Long): Boolean = noProgressMs >= STALL_MS
}
