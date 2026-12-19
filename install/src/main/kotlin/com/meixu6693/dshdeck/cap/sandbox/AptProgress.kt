package com.meixu6693.dshdeck.cap.sandbox

/**
 * Strict parser and reducer for the guest's ASCII APT events. Absolute counters make
 * repeated lines idempotent; a changed total (a new signed plan) starts a new baseline.
 * Malformed, unknown, duplicate, stale or regressed lines never advance the stage.
 */
object AptProgress {
    enum class Stage {
        INDEX,
        PROBE,
        FETCH,
        UNPACK,
        VERIFY,
    }

    sealed interface Event {
        data class Progress(
            val stage: Stage,
            val receivedBytes: Long,
            val totalBytes: Long?,
            val packagesDone: Int?,
            val packagesTotal: Int?,
            val bytesPerSecond: Long?,
        ) : Event

        data class Retry(val reason: String) : Event
        data class Fail(val reason: String) : Event
    }

    data class State(
        val stage: Stage? = null,
        val receivedBytes: Long? = null,
        val totalBytes: Long? = null,
        val packagesDone: Int? = null,
        val packagesTotal: Int? = null,
        val bytesPerSecond: Long? = null,
        val retryReason: String? = null,
        val failure: String? = null,
    )

    private val RETRY_REASONS = setOf("slow", "stalled", "network")
    private val FAIL_REASONS = setOf("config", "integrity", "signature", "install", "disk", "index")
    private const val MAX_LINE = 256

    fun parseLine(line: String): Event? {
        val text = stripLineEnding(line) ?: return null
        if (text.isEmpty() || text.length > MAX_LINE) return null
        if (text.any { it.code !in 0x20..0x7e }) return null
        val parts = text.split(' ')
        if (parts.any { it.isEmpty() }) return null
        return when (parts[0]) {
            "DECK_APT_PROGRESS" -> parseProgress(parts)
            "DECK_APT_RETRY" -> {
                if (parts.size != 2 || parts[1] !in RETRY_REASONS) return null
                Event.Retry(parts[1])
            }
            "DECK_APT_FAIL" -> {
                if (parts.size != 2 || parts[1] !in FAIL_REASONS) return null
                Event.Fail(parts[1])
            }
            else -> null
        }
    }

    fun reduce(previous: State?, event: Event?): State {
        val prev = previous ?: State()
        if (event == null) return prev
        if (prev.failure != null) return prev
        return when (event) {
            is Event.Retry -> prev.copy(retryReason = event.reason)
            is Event.Fail -> prev.copy(failure = event.reason)
            is Event.Progress -> reduceProgress(prev, event)
        }
    }

    private fun reduceProgress(prev: State, event: Event.Progress): State {
        val prevStage = prev.stage
        if (prevStage != null) {
            if (event.stage.ordinal < prevStage.ordinal) return prev
            if (event.stage.ordinal > prevStage.ordinal) {
                return State(
                    stage = event.stage,
                    receivedBytes = event.receivedBytes,
                    totalBytes = event.totalBytes,
                    packagesDone = event.packagesDone,
                    packagesTotal = event.packagesTotal,
                    bytesPerSecond = event.bytesPerSecond,
                    retryReason = null,
                    failure = null,
                )
            }
        }

        val planChanged = event.totalBytes != null && prev.totalBytes != null &&
            event.totalBytes != prev.totalBytes
        if (!planChanged) {
            val bytesRegressed = prev.receivedBytes != null && event.receivedBytes < prev.receivedBytes
            val packagesRegressed = prev.packagesTotal != null && prev.packagesTotal == event.packagesTotal &&
                prev.packagesDone != null && event.packagesDone != null &&
                event.packagesDone < prev.packagesDone
            if (bytesRegressed || packagesRegressed) return prev
        }

        val retryReason = when {
            prev.retryReason == "slow" &&
                (event.bytesPerSecond == null ||
                    event.bytesPerSecond < AptDownloadPolicy.SLOW_BYTES_PER_SECOND) -> "slow"
            else -> null
        }
        return State(
            stage = event.stage,
            receivedBytes = event.receivedBytes,
            totalBytes = event.totalBytes,
            packagesDone = event.packagesDone,
            packagesTotal = event.packagesTotal,
            bytesPerSecond = event.bytesPerSecond,
            retryReason = retryReason,
            failure = null,
        )
    }

    private fun parseProgress(parts: List<String>): Event.Progress? {
        if (parts.size != 7) return null
        val stage = when (parts[1]) {
            "INDEX" -> Stage.INDEX
            "PROBE" -> Stage.PROBE
            "FETCH" -> Stage.FETCH
            "UNPACK" -> Stage.UNPACK
            "VERIFY" -> Stage.VERIFY
            else -> return null
        }
        val received = requiredNumber(parts[2], max = Long.MAX_VALUE) ?: return null
        val totalRaw = optionalNumber(parts[3], max = Long.MAX_VALUE) ?: return null
        val total = totalRaw.takeUnless { it == UNKNOWN }
        if (total != null && received > total) return null
        val doneLong = requiredNumber(parts[4], max = Int.MAX_VALUE.toLong()) ?: return null
        val totalPkgsRaw = optionalNumber(parts[5], max = Int.MAX_VALUE.toLong()) ?: return null
        val totalPkgsLong = totalPkgsRaw.takeUnless { it == UNKNOWN }
        if (totalPkgsLong != null && doneLong > totalPkgsLong) return null
        val rateRaw = optionalNumber(parts[6], max = Long.MAX_VALUE) ?: return null
        val rate = rateRaw.takeUnless { it == UNKNOWN }
        return Event.Progress(
            stage = stage,
            receivedBytes = received,
            totalBytes = total,
            packagesDone = doneLong.toInt(),
            packagesTotal = totalPkgsLong?.toInt(),
            bytesPerSecond = rate,
        )
    }

    private fun requiredNumber(token: String, max: Long): Long? {
        if (token.isEmpty() || token.any { it !in '0'..'9' }) return null
        val value = token.toLongOrNull() ?: return null
        return value.takeIf { it in 0..max }
    }

    private fun optionalNumber(token: String, max: Long): Long? {
        if (token == "-1") return UNKNOWN
        return requiredNumber(token, max)
    }

    private fun stripLineEnding(line: String): String? {
        var text = line
        if (text.endsWith('\n')) text = text.dropLast(1)
        if (text.endsWith('\r')) text = text.dropLast(1)
        if (text.any { it == '\r' || it == '\n' || it == '\u0000' }) return null
        return text
    }

    private const val UNKNOWN = Long.MIN_VALUE
}
