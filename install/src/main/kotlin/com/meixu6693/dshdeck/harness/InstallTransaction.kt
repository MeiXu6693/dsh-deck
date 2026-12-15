package com.meixu6693.dshdeck.harness

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A failed, cancelled or malformed stage must never replace the active selection. */
suspend fun installVerifiedRelease(
    generation: String,
    version: String,
    channel: HarnessChannel,
    activate: (DshSelection) -> Unit,
    stage: suspend (root: String) -> String,
) {
    require(DshInstall.version.matches(version))
    val id = UUID.randomUUID().toString().replace("-", "")
    val digest = stage(DshSelection.rootFor(id))
    currentCoroutineContext().ensureActive()
    activate(DshSelection(generation, id, HarnessRuntimeIdentity(version, digest, channel)))
}
