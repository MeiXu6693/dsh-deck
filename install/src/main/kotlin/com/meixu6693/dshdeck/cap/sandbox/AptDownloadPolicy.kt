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

/** Only change preferred order on sustained low throughput. APT owns per-file fallback. */
object AptDownloadPolicy {
    fun rank(samples: List<AptMirrorSample>): List<String> =
        samples.sortedByDescending { it.rate }.map { it.mirror }.distinct()

    fun rounds(order: List<String>): List<List<String>> {
        val mirrors = order.distinct()
        return mirrors.indices.take(4).map { mirrors.drop(it) + mirrors.take(it) }
    }
}
