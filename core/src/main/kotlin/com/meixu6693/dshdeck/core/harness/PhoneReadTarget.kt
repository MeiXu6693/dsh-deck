package com.meixu6693.dshdeck.core.harness

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Trusted, per-call window target fixed by Deck after admission succeeds.
 * Created only on the device side; never parsed from MCP arguments or JSON.
 */
class PhoneReadTarget(
    val admission: PhoneCallAdmission,
    val metadata: AndroidUseMetadata,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhoneReadTarget>
}

/**
 * Narrow permit for an explicit launch after manual control is returned.
 * Created only after Deck has verified the selected CUA application identity,
 * target package/user, login/lease state and Android Use admission.
 */
class PhoneLaunchRecovery(
    val admission: PhoneCallAdmission,
    val packageName: String,
    val user: Int,
    val tool: String,
    val manualVersion: Long,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhoneLaunchRecovery>
}
