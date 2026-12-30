package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Read an existing store without initializing a guest, even before the process chooses its backend. */
internal class RuntimeReceipt(private val backend: GuestBackend) {
    private val image = backend.image
    val engineSha = if (backend == GuestBackend.Appine) BuildConfig.APPINE_SHA else BuildConfig.GUEST_SHA
    val engineBytes = if (backend == GuestBackend.Appine) BuildConfig.APPINE_BYTES else BuildConfig.GUEST_BYTES
    val installedHashes = when (image) {
        GuestImage.Debian -> setOf(image.sha256, BuildConfig.ROOTFS_SWR_SHA)
        GuestImage.AlpineNix -> setOf(image.sha256)
    }

    // A store keeps its original writer and generation across compatible engine upgrades.
    private val compatibleStoreWriters = if (backend == GuestBackend.Janux) {
        BuildConfig.JANUX_STORE_WRITERS.split(',').toSet()
    } else setOf(engineSha)

    internal data class Installed(val version: String, val sha256: String, val writer: String, val installedAt: Long) {
        fun matches(version: String, archives: Set<String>) = this.version == version && sha256 in archives
    }

    internal fun acceptsWriter(sha256: String) = sha256 in compatibleStoreWriters

    /** A complete receipt may describe a previous image. A partial one cannot authorize migration. */
    internal fun compatibleReceipt(root: File): Installed? = runCatching {
        require(Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS))
        require(Files.isDirectory(File(root, backend.storeName).toPath(), LinkOption.NOFOLLOW_LINKS))
        val marker = File(root, "runtime-installed.json")
        require(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.length() in 1L..4096L)
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        // Receipts predating the backend field were written exclusively by Appine.
        val tag = fields["backend"]?.jsonPrimitive
        if (tag == null) require(backend == GuestBackend.Appine)
        else require(tag.isString && tag.content == backend.id)
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        val writer = text(backend.digestKey)
        require(acceptsWriter(writer))
        val version = text("version")
        val hash = text("sha256")
        require(version.isNotBlank() && hash.matches(SHA256))
        val time = fields.getValue("installedAt").jsonPrimitive
        val installedAt = requireNotNull(time.longOrNull)
        require(!time.isString && installedAt > 0)
        Installed(version, hash, writer, installedAt)
    }.getOrNull()

    /** Validate the host-owned installation receipt before selecting or reusing the store. */
    internal fun generation(
        root: File,
        version: String = image.version,
        archives: Set<String> = installedHashes,
    ): String? = compatibleReceipt(root)?.takeIf { it.matches(version, archives) }?.let {
        "${it.sha256}-${it.installedAt}"
    }

    private companion object {
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}
