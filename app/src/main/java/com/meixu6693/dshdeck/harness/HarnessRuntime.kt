package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import java.io.File

/** The device provisions the guest base on channel selection. DSH is selected only after a verified npm install. */
internal class HarnessRuntime(private val context: Context) {
    private val sandbox get() = BundledRuntime.backend.root(context)
    private val bundledStore get() = File(sandbox, BundledRuntime.STORE_NAME)
    private val selectionFile get() = File(sandbox, "dsh-selection.json")

    internal fun generation(): String? = BundledRuntime.generation(sandbox)

    val selection: DshSelection? get() = generation()?.let { DshSelection.load(selectionFile, it) }
    val installed: Boolean get() = selection != null
    val activeVersion: String? get() = activeIdentity?.version
    val activeIdentity: HarnessRuntimeIdentity? get() = selection?.identity

    // A corrected lock can replace a broken graph at the same CLI version.
    // Unpinned channels have their own resolved graph and keep their identity.
    val reusableIdentity: HarnessRuntimeIdentity? get() = selection?.let { selected ->
        selected.identity.takeIf {
            it.version != BuildConfig.INSTALL_DSH_VERSION ||
                (selected.recipeSha256 ?: it.payloadSha256) == BuildConfig.INSTALL_LOCK_SHA
        }
    }

    fun activate(candidate: DshSelection) = synchronized(selectionLock) {
        check(candidate.generation == generation()) { "Runtime store changed during installation" }
        candidate.save(selectionFile)
    }

    fun active(): File? = bundledStore.takeIf { installed }

    fun recordChannel(runtime: HarnessRuntimeIdentity, channel: HarnessChannel) = synchronized(selectionLock) {
        val active = checkNotNull(selection)
        check(active.identity == runtime)
        activate(active.copy(identity = runtime.copy(channel = channel)))
    }

    // Pin the selection before starting a host. Web, ACP and SDK may overlap an upgrade.
    class HostRelease(val selection: DshSelection) : AutoCloseable {
        override fun close() {
            synchronized(selectionLock) { hosts.remove(this) }
        }
    }

    fun acquireHost(): HostRelease = synchronized(selectionLock) {
        HostRelease(checkNotNull(selection) { "Choose and install a DSH channel first." }).also { hosts.add(it) }
    }

    fun protectedReleases(ready: DshSelection): Set<String>? = synchronized(selectionLock) {
        if (selection != ready) return null
        hosts.mapTo(mutableSetOf(ready.id)) { it.selection.id }
    }

    private companion object {
        val hosts = mutableSetOf<HostRelease>()
        val selectionLock = Any()
    }
}
