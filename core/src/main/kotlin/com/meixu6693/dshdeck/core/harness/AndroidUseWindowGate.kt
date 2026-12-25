package com.meixu6693.dshdeck.core.harness

/**
 * Pure admission checks for Android Use window reads. Kept in core so the
 * device-side target binding and the post-tool completion check share one
 * definition and can be exercised without Android framework classes.
 */
object AndroidUseWindowGate {
    private val READ_OBSERVATIONS = setOf("phone_list_elements", "phone_screenshot", "phone_observe")

    /**
     * Return the failure code for [expected] against the freshly resolved [current],
     * or null when the call may proceed.
     */
    fun expectedError(
        name: String, appPackage: String?, appUser: Int?,
        expected: AndroidUseMetadata?, current: AndroidUseMetadata?,
    ): String? {
        if (expected == null) return null
        if (appPackage == null || appUser == null) return "phone_target_changed"
        if (expected.packageName != appPackage || expected.user != appUser) return "phone_target_changed"
        if (current == null) return if (name == "phone_launch_app") null else "phone_metadata_unavailable"
        if (current.packageName != expected.packageName || current.user != expected.user ||
            current.displayId != expected.displayId || !current.validDisplay() ||
            current.displayInstance != expected.displayInstance
        ) return "phone_target_changed"
        if (name == "phone_launch_app") return if (current.generation < expected.generation) "phone_screen_changed" else null
        return if (name in READ_OBSERVATIONS) {
            if (current.sameReadTarget(expected)) null else "phone_screen_changed"
        } else {
            if (current.sameTarget(expected, requireWindow = true)) null else "phone_screen_changed"
        }
    }

    /**
     * Recheck the target after a successful observation: the first target stays
     * authoritative and a different window or generation fails closed.
     */
    fun observationCompletionError(observed: AndroidUseMetadata?, current: AndroidUseMetadata?): String? = when {
        observed == null || current == null -> "phone_metadata_unavailable"
        !current.sameTarget(observed, requireWindow = true) -> "phone_screen_changed"
        else -> null
    }

    /**
     * Pick the immutable read target for [admission]. A device-side [readTarget]
     * bound to this exact admission wins; otherwise the caller's expected target
     * remains the strict screenshot/input target.
     */
    fun readTarget(admission: PhoneCallAdmission?, readTarget: PhoneReadTarget?): AndroidUseMetadata? =
        readTarget?.takeIf { it.admission === admission }?.metadata ?: admission?.expectedAndroidUse
}
