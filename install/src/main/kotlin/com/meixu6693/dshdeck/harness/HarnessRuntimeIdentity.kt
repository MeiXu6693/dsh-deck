package com.meixu6693.dshdeck.harness

/** The installed version, its directory identity and the channel that selected it. */
data class HarnessRuntimeIdentity(
    val version: String,
    val payloadSha256: String,
    val channel: HarnessChannel,
)
