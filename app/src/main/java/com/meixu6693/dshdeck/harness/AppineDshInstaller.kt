package com.meixu6693.dshdeck.harness

import android.content.res.AssetManager
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.RuntimeRecipe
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
        guest.writeFile(store, "$root/package.json", DshInstall.manifest(version, HarnessPluginBootstrap.bundleName))
    }

    suspend fun installPackages(progressChanged: (NpmInstallProgress) -> Unit) {
        // npm verifies tarball integrity. Do not run dependency install scripts or
        // forward profile credentials. A failed attempt cannot select this directory.
        MirrorRoute.first(MirrorRoute.npmRegistries()) { registry ->
            val progress = NpmFetchLog(registry)
            progressChanged(progress.snapshot(0))
            val npmEnv = AppineEnvironment.base(
                home = "$root/.home", network = true, proxy = DshInstall.proxy(configuredProxy, registry),
                extra = mapOf("npm_config_cache" to "/var/cache/deck-npm", "DSH_HOME" to "$root/.check"),
            )
            val outcome = guest.run(store, DshInstall.npm(registry), root, npmEnv, 900_000) { line ->
                if (progress.record(line)) progressChanged(progress.snapshot(0))
            }
            check(!outcome.timedOut && outcome.exitCode == 0) {
                "npm install failed (exit " + outcome.exitCode + ", timeout=" + outcome.timedOut + ")"
            }
        }
    }

    suspend fun prepareNativeAddons(assets: AssetManager) {
        val script = "deck-native-addons.cjs"
        guest.writeFile(store, "$root/$script", assets.open("harness/$script").use { it.readBytes() }, 420)
        suspend fun build() = guest.run(store, listOf("/usr/bin/node", script), root, env, 600_000)
        var result = build()
        // The installer exits 75 before touching any package if the toolchain is missing.
        if (!result.timedOut && result.exitCode == 75) {
            val recipe = RuntimeRecipe.parse(assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() })
            MirrorRoute.first(recipe.mirrors) { mirror ->
                val apkEnv = AppineEnvironment.base(network = true, proxy = DshInstall.proxy(configuredProxy, mirror))
                val apk = guest.run(store, listOf(
                    "/sbin/apk", "--repositories-file", "/dev/null", "-X", "$mirror/main", "-X", "$mirror/community",
                    "add", "--no-cache", "--no-progress", "make", "g++", "nodejs-dev~" + BundledRuntime.NODE_VERSION,
                ), "/", apkEnv, 900_000)
                check(!apk.timedOut && apk.exitCode == 0) { "Alpine build tools unavailable (exit ${apk.exitCode})" }
            }
            result = build()
        }
        check(!result.timedOut && result.exitCode == 0) {
            "Native addon build or verification failed (exit ${result.exitCode}, timeout=${result.timedOut})"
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
