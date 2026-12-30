package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Janux uses the APK executable and a private, verified Alpine/Nix store. */
object BundledRuntime {
    const val ABI = "arm64-v8a"
    const val ASSET = "janux/closure.json"
    const val LIBRARY = "libjanux.so"
    const val STORE_NAME = "r"
    const val VERSION = "alpine321-nix-node26-r3"
    const val SHA256 = "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea"
    const val BYTES = 3850365L
    const val DISTRO = "alpine-3.21-nix"
    const val LIBC = "glibc"
    const val NODE_VERSION = BuildConfig.NODE_MAJOR
    const val NODE_ABI = BuildConfig.NODE_ABI
    const val NODE_DIST_VERSION = BuildConfig.NODE_DIST_VERSION
    const val ENGINE_SHA256 = BuildConfig.GUEST_SHA
    const val ENGINE_BYTES = BuildConfig.GUEST_BYTES
    internal const val RELEASE_FILE = "/etc/alpine-release"
    internal val releasePattern = Regex("3[.]21[.][0-9]+")
    internal const val VERIFY_RELEASE =
        "grep -q '^ID=alpine$' /etc/os-release && test -x /usr/bin/nix && test -x /usr/bin/bwrap"

    internal fun root(context: Context) = File(context.noBackupFilesDir, "j")

    class Variant(
        val abi: String,
        val asset: String,
        val version: String,
        val sha256: String,
        val bytes: Long,
    )

    val arm64 = Variant(ABI, ASSET, VERSION, SHA256, BYTES)
    fun forAbis(abis: List<String>): Variant? = if (ABI in abis) arm64 else null

    // Only Janux writers whose on-disk format has been verified may reopen this store.
    private val compatibleStoreWriters = setOf(
        ENGINE_SHA256, "bd2e95e439f7fcf5dd4af476ee9e9464aa9ecf363d228b0fbb58ddf9a53a5632",
    )

    internal fun compatibleReceipt(root: File) = runCatching {
        val marker = File(root, "runtime-installed.json")
        require(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.length() in 1L..4096L)
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        val tag = fields.getValue("backend").jsonPrimitive
        require(tag.isString && tag.content == "janux")
        val writer = fields.getValue("libjanuxSha256").jsonPrimitive
        require(writer.isString && writer.content in compatibleStoreWriters)
        fields
    }.getOrNull()

    /** Validate the host-owned installation receipt before selecting or reusing the store. */
    internal fun generation(
        root: File,
        version: String = VERSION,
        archive: String = SHA256,
    ): String? = runCatching {
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(File(root, STORE_NAME).toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        val fields = compatibleReceipt(root) ?: return null
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        val hash = text("sha256")
        val time = fields.getValue("installedAt").jsonPrimitive
        require(!time.isString && (time.longOrNull ?: 0L) > 0)
        require(text("version") == version && hash == archive)
        "$hash-$time"
    }.getOrNull()
}
