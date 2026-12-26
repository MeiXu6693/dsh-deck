package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineRuntime

/** Legacy entry point for device probes that require the Appine store format. */
internal val SharedAppineRuntime: AppineRuntime
    get() = SharedGuestRuntime as? AppineRuntime ?: error("This probe requires Appine")
