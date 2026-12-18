package com.meixu6693.dshdeck.harness

/**
 * Compatibility entry for the Web profile bundle registration. The actual
 * files live in the DSH home store and are written by deck-register-bundle.cjs;
 * no host-side Android home mirror is involved.
 */
internal class HarnessPluginBootstrap(private val store: DshHomeStore) {
    suspend fun installDefaults(runtimeRoot: String) = store.ensureDefaultBundle(runtimeRoot)

    companion object {
        const val bundleName = DshInstall.BUNDLE_NAME
    }
}
