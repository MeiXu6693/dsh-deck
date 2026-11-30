package com.meixu6693.dshdeck.harness

/** The marker also commits to the bundled asset bytes, not just the package version. */
internal fun bundledStamp(version: String, versionCode: Int, digest: String): String =
    version + "\n" + versionCode + "\n" + digest + "\n"
