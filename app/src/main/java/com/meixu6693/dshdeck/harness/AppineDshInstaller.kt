package com.meixu6693.dshdeck.harness

import android.util.Log
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import com.meixu6693.dshdeck.cap.sandbox.SharedAppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import java.io.File

/** Stages one release in a fresh guest directory. No access to the active selection. */
internal class AppineDshInstaller(
    private val store: File,
    private val root: String,
    private val configuredProxy: String,
) {
    private val guest = SharedAppineRuntime
    private val env = AppineEnvironment.base(
        home = "$root/.home", network = false, extra = mapOf("DSH_HOME" to "$root/.check"),
    )

    fun configureDns(servers: List<String>) {
        val resolvers = servers.joinToString("") { "nameserver $it\n" }
        guest.writeFile(store, "/etc/resolv.conf", resolvers.encodeToByteArray(), 420)
    }

    suspend fun bootstrap(archive: ByteArray, version: String) {
        guest.writeFile(store, "$root/npm.tgz", archive)
        val bootstrap = guest.run(store, listOf("/bin/sh", "-c", DshInstall.unpack), root, env, 60_000)
        check(!bootstrap.timedOut && bootstrap.exitCode == 0 &&
            bootstrap.output.decodeToString().trim() == DshInstall.NPM_VERSION) { "npm CLI preparation failed" }
        guest.writeFile(store, "$root/package.json", DshInstall.manifest(version, DshInstall.BUNDLE_NAME))
    }

    suspend fun installPackages(
        order: List<String>,
        lock: ByteArray?,
        progressChanged: (NpmInstallProgress) -> Unit,
    ) {
        require(order.size == MirrorRoute.npmRegistries().size && order.containsAll(MirrorRoute.npmRegistries()))
        if (lock != null) guest.writeFile(store, "$root/package-lock.json", lock)
        val command = if (lock != null) "ci" else "install"
        // npm verifies tarball integrity. Do not run dependency install scripts or
        // forward profile credentials. A failed attempt cannot select this directory.
        MirrorRoute.first(order) { registry ->
            val progress = NpmFetchLog(registry)
            progressChanged(progress.snapshot(0))
            val npmEnv = AppineEnvironment.base(
                home = "$root/.home", network = true, proxy = DshInstall.proxy(configuredProxy, registry),
                extra = mapOf("npm_config_cache" to "/var/cache/deck-npm", "DSH_HOME" to "$root/.check"),
            )
            val host = java.net.URI(registry).host
            Log.i("DeckNpmRuntime", "npm start command=$command host=$host")
            val outcome = guest.run(store, DshInstall.npm(registry, lock != null), root, npmEnv, 900_000) { line ->
                if (progress.record(line)) progressChanged(progress.snapshot(0))
            }
            val counts = progress.snapshot(0)
            Log.i("DeckNpmRuntime", "npm end command=$command host=$host exit=${outcome.exitCode} " +
                "elapsedMs=${outcome.durationMs} metadata=${counts.metadata} archives=${counts.archives} " +
                "timersMs=${progress.timings()}")
            check(!outcome.timedOut && outcome.exitCode == 0) {
                "npm install failed (exit " + outcome.exitCode + ", timeout=" + outcome.timedOut + ")"
            }
        }
    }

    suspend fun verifiedDigest(version: String): String {
        val validation = guest.run(store, listOf("/usr/bin/node", "-e", DshInstall.verify, version,
            BundledRuntime.KOFFI_VERSION), root, env, 60_000)
        check(!validation.timedOut && validation.exitCode == 0) { "DSH package validation failed (exit " + validation.exitCode + ")" }
        val cli = guest.run(store, listOf("/usr/bin/node", "node_modules/@deepseek-ai/dsh/lib/bin.js",
            "--profile", "web", "--dump-config"), root, env, 90_000)
        check(!cli.timedOut && cli.exitCode == 0 && cli.output.isNotEmpty()) { "DSH Web configuration check failed" }
        return checkNotNull(guest.readFile(store, "$root/verified.sha256")).decodeToString()
    }
}
