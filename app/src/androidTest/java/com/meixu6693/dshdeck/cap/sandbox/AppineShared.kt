package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineRuntime

/** Only Appine device probes require this store format. */
internal val SharedAppineRuntime: AppineRuntime
    get() = SharedGuestRuntime as? AppineRuntime ?: error("This probe requires Appine")
