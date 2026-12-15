package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.settings.NetProxyStore
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Install the selected npm release using Node and npm inside the Appine store. */
internal class HarnessNpmInstaller(private val context: Context) {
    enum class Phase { Preparing, Installing, Done }

    private val registry = DshRegistry(context)

    suspend fun resolveVersion(channel: HarnessChannel): String = registry.resolveVersion(channel)

    suspend fun install(channel: HarnessChannel, onPhase: (Phase, NpmInstallProgress) -> Unit): String =
        install(channel, resolveVersion(channel), onPhase = onPhase)

    suspend fun install(
        channel: HarnessChannel,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ): String = installLock.withLock {
        require(DshInstall.version.matches(version))
        onPhase(Phase.Preparing, NpmInstallProgress())
        RuntimePreparer.ensure(context, retryFailed = true, allowDownload = true)?.join()
        withContext(Dispatchers.IO) {
            val dirs = SandboxDirs(context)
            val runtime = HarnessRuntime(context)
            val status = SandboxState.get(context).status.value
            if (status is SandboxStatus.Broken) error(status.reason)
            check(status is SandboxStatus.Ready && status.network) { "Appine requires network access for npm" }
            dirs.tree.shared {
                val generation = checkNotNull(runtime.generation()) { "Appine base is not ready" }
                val active = runtime.activeIdentity
                if (active?.version == version) {
                    runtime.recordChannel(active, channel)
                } else {
                    installVerifiedRelease(generation, version, channel, runtime::activate) { root ->
                        val installer = AppineDshInstaller(dirs.rootfs, root, NetProxyStore.get(context).get())
                        installer.configureDns(AndroidSandbox(context, SandboxState.get(context)).harnessDns())
                        onPhase(Phase.Installing, NpmInstallProgress())
                        installer.bootstrap(registry.npmArchive(), version)
                        installer.installPackages { onPhase(Phase.Installing, it) }
                        onPhase(Phase.Preparing, NpmInstallProgress())
                        installer.verifiedDigest(version)
                    }
                }
                HarnessSettings(context).updateChannel = channel
                onPhase(Phase.Done, NpmInstallProgress())
                version
            }
        }
    }

    private companion object {
        val installLock = Mutex()
    }
}

/** A failed, cancelled or malformed stage must never replace the active selection. */
internal suspend fun installVerifiedRelease(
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
