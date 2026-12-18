package com.meixu6693.dshdeck.harness

import java.io.File
import java.nio.file.Files
import org.json.JSONObject

/**
 * Points upstream `@vscode/ripgrep` at the ripgrep executable that ships inside the APK.
 *
 * Android 10+ only allows execve() of apk_data_file, so Deck packages GNU tools as
 * native libraries (`libdeckrg.so` in nativeLibraryDir) and keeps data-directory
 * copies non-executable. `@vscode/ripgrep` resolves the platform package
 * `@vscode/ripgrep-<process.platform>-<process.arch>/bin/rg` with require.resolve;
 * for the Termux bionic Node that is `android-arm64`, for a glibc Linux Node it is
 * `linux-arm64`. This helper creates the package metadata (and, for linux, replaces
 * the downloaded glibc binary) with a symlink into nativeLibraryDir, so the upstream
 * resolver, argument list, output and exit codes stay untouched.
 */
internal object AndroidRipgrepPlatform {
    private val SUFFIXES = listOf("android-arm64", "linux-arm64")

    /** Idempotent: runs after npm install and after a runtime switch. */
    fun install(runtime: File, nativeDir: File) {
        val native = File(nativeDir, "libdeckrg.so")
        if (!native.isFile) return
        val version = rgVersion(runtime) ?: return
        for (suffix in SUFFIXES) {
            val dir = File(runtime, "node_modules/@vscode/ripgrep-$suffix")
            val bin = File(dir, "bin")
            bin.mkdirs()
            val manifest = File(dir, "package.json")
            if (!manifest.isFile) {
                manifest.writeText(
                    JSONObject()
                        .put("name", "@vscode/ripgrep-$suffix")
                        .put("version", version)
                        .put("private", true)
                        .put("description", "Deck-packaged ripgrep (nativeLibraryDir)")
                        .toString(2) + "\n",
                )
            }
            val link = File(bin, "rg")
            val current = runCatching { Files.readSymbolicLink(link.toPath()) }.getOrNull()
            if (current?.toString() != native.path) {
                Files.deleteIfExists(link.toPath())
                Files.createSymbolicLink(link.toPath(), native.toPath())
            }
        }
    }

    /** Version of the upstream wrapper package, so the synthetic package matches its family. */
    private fun rgVersion(runtime: File): String? = runCatching {
        val manifest = File(runtime, "node_modules/@vscode/ripgrep/package.json")
        if (!manifest.isFile) return null
        JSONObject(manifest.readText()).optString("version").takeIf { it.isNotEmpty() }
    }.getOrNull()
}
