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
    /** Signed Android Use request for pixels without registering another accessibility tree. */
    val captureOnly: Boolean = false,
    /** Application selected via the host CUA provider, never a model argument. */
    val cuaApplicationId: String? = null,
    /** Android Use protocol version for this request; v3 resolves stable refs on fresh state. */
    val androidUseVersion: Int = 2,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PhoneCallAdmission>
}
