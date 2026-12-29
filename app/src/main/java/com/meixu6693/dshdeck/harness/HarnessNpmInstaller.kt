package com.meixu6693.dshdeck.harness

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SharedGuestRuntime
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.settings.NetProxyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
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
        integrity: String? = null,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ): String = installLock.withLock {
        require(DshInstall.version.matches(version))
        onPhase(Phase.Preparing, NpmInstallProgress())
        withContext(Dispatchers.IO) {
            val preparation = RuntimePreparer.prepare(context)
            // Only overlap HTTP with a permitted fresh preparation. Never write the guest before Ready.
            supervisorScope {
                val prefetch = preparation?.let { async { registry.prepareNpm() } }
                preparation?.join()
                installReady(channel, version, integrity, onPhase) { prefetch?.await() ?: registry.prepareNpm() }
            }
        }
    }

    private suspend fun installReady(
        channel: HarnessChannel,
        version: String,
        integrity: String?,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
        npm: suspend () -> NpmBootstrap,
    ): String {
        val dirs = SandboxDirs(context)
        val runtime = HarnessRuntime(context)
        val status = SandboxState.get(context).status.value
        if (status is SandboxStatus.Broken) error(status.reason)
        check(status is SandboxStatus.Ready && status.network) { "Appine requires network access for npm" }
        return dirs.tree.shared {
            val generation = checkNotNull(runtime.generation()) { "Appine base is not ready" }
            val before = runtime.selection
            val settingsChannel = HarnessSettings(context).updateChannel
            val compatibility = RuntimeCompatibility(context)
            val active = runtime.reusableIdentity
            if (active?.version == version) {
                val result = compatibility.inspect(checkNotNull(before).root, version, integrity = integrity)
                if (!result.allowed) throw RuntimeCompatibility.Rejected(result)
                runtime.recordChannel(active, channel)
            } else {
                if (before != null && before.identity.version != version) {
                    val preview = compatibility.inspect(before.root, version, preview = true)
                    if (!preview.allowed) throw RuntimeCompatibility.Rejected(preview)
                }
                installVerifiedRelease(generation, version, channel, { candidate ->
                    if (runtime.selection != before || HarnessSettings(context).updateChannel != settingsChannel) {
                        throw RuntimeInstallFailure(R.string.channel_setup_changed)
                    }
                    runtime.activate(candidate.copy(recipeSha256 = BuildConfig.INSTALL_LOCK_SHA))
                }) { root ->
                    val installer = AppineDshInstaller(dirs.rootfs, root, NetProxyStore.get(context).get())
                    installer.configureDns(AndroidSandbox(context, SandboxState.get(context)).harnessDns())
                    onPhase(Phase.Installing, NpmInstallProgress())
                    val inputs = npm()
                    val seed = if (before == null) registry.initialBundle() else {
                        val lock = checkNotNull(SharedGuestRuntime.readFile(dirs.rootfs, "${before.root}/package-lock.json"))
                        DshInstall.installedBundle(lock, before.identity.payloadSha256)
                    }
                    val plan = context.assets.open(DshInstall.LOCK_ASSET).use {
                        DshInstall.plan(version, it.readBytes(), BuildConfig.INSTALL_LOCK_SHA, seed)
                    }
                    timed("bootstrap") { installer.bootstrap(inputs.archive, plan.manifest) }
                    installer.installPackages(inputs.registries, plan.lock) { onPhase(Phase.Installing, it) }
                    onPhase(Phase.Preparing, NpmInstallProgress())
                    val script = context.assets.open(DshInstall.REGISTER_ASSET).bufferedReader().use { it.readText() }
                    val digest = timed("verify") { installer.verifiedDigest(script, plan.pins) }
                    if (plan.lock != null && digest != BuildConfig.INSTALL_LOCK_SHA) {
                        throw RuntimeInstallFailure(R.string.channel_setup_integrity)
                    }
                    // The verified seed stays hidden. HarnessHost registers it after activation.
                    val result = compatibility.inspect(root, version, integrity = integrity, staged = true)
                    if (!result.allowed) throw RuntimeCompatibility.Rejected(result)
                    digest
                }
            }
            HarnessSettings(context).updateChannel = channel
            onPhase(Phase.Done, NpmInstallProgress())
            version
        }
    }

    /** Run only after the replacement Web host answers its readiness probe. */
    suspend fun pruneReleases(ready: DshSelection) = installLock.withLock {
        val dirs = SandboxDirs(context)
        dirs.tree.shared {
            val keep = HarnessRuntime(context).protectedReleases(ready) ?: return@shared
            val script = """
                const fs = require('node:fs')
                const dir = '/opt/deck-releases'
                const keep = new Set(process.argv.slice(1))
                if (fs.realpathSync(dir) !== dir || process.cwd() !== dir + '/' + process.argv[1]) process.exit(1)
                for (const entry of fs.readdirSync(dir, {withFileTypes: true})) {
                  if (!entry.isDirectory() || !/^[a-f0-9]{32}$/.test(entry.name) || keep.has(entry.name)) continue
                  fs.rmSync(dir + '/' + entry.name, {recursive: true, force: true})
                }
                // Only Deck's npm download cache. Keep failed installs resumable until a host is ready.
                const cache = '/var/cache/deck-npm/_cacache'
                if (fs.existsSync(cache) && fs.realpathSync(cache) === cache && fs.lstatSync(cache).isDirectory()) {
                  fs.rmSync(cache, {recursive: true, force: true})
                }
            """.trimIndent()
            val result = SharedGuestRuntime.run(
                dirs.rootfs, listOf("/usr/bin/node", "-e", script, ready.id) + (keep - ready.id), ready.root,
                com.meixu6693.dshdeck.core.sandbox.GuestEnvironment.base(home = "/tmp", network = false),
                120_000,
            )
            check(!result.timedOut && result.exitCode == 0) { "DSH release cleanup deferred" }
        }
    }

    private suspend fun <T> timed(stage: String, run: suspend () -> T): T {
        val start = System.nanoTime()
        try {
            return run()
        } finally {
            Log.i("DeckNpmRuntime", "npm stage=$stage elapsedMs=${(System.nanoTime() - start) / 1_000_000}")
        }
    }

    private companion object {
        val installLock = Mutex()
    }
}
