package com.meixu6693.dshdeck.core.harness

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Admission captured before a phone call can wait for a binding, approval or device. */
class PhoneCallAdmission(
    val task: String?,
    val valid: () -> Boolean,
    /** Trusted Android Use expectation supplied only in request `_meta.androidUse`. */
    val expectedAndroidUse: AndroidUseMetadata? = null,
    val androidUse: Boolean = expectedAndroidUse != null,
    val captureWindow: Boolean = false,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhoneCallAdmission>
}
