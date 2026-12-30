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

    // Add a previous engine digest only after checking its stores with the new engine.
    private val compatibleStoreWriters = if (backend == GuestBackend.Janux) {
        setOf(
            engineSha,
            "40a4169aea81201a5a8b4e1bca098b3c3a14b6c774cf95e54f31ed1c15e99db5", // Oronix 0.5.10
            "bd2e95e439f7fcf5dd4af476ee9e9464aa9ecf363d228b0fbb58ddf9a53a5632",
        )
    } else setOf(engineSha)

    internal fun compatibleReceipt(root: File) = runCatching {
        val marker = File(root, "runtime-installed.json")
        require(Files.isRegularFile(marker.toPath(), LinkOption.NOFOLLOW_LINKS) && marker.length() in 1L..4096L)
        val fields = Json.parseToJsonElement(marker.readText()).jsonObject
        // Receipts predating the backend field were written exclusively by Appine.
        val tag = fields["backend"]?.jsonPrimitive
        if (tag == null) require(backend == GuestBackend.Appine)
        else require(tag.isString && tag.content == backend.id)
        val writer = fields.getValue(backend.digestKey).jsonPrimitive
        require(writer.isString && writer.content in compatibleStoreWriters)
        fields
    }.getOrNull()

    /** Validate the host-owned installation receipt before selecting or reusing the store. */
    internal fun generation(
        root: File,
        version: String = image.version,
        archives: Set<String> = installedHashes,
    ): String? = runCatching {
        if (!Files.isDirectory(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isDirectory(File(root, backend.storeName).toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        val fields = compatibleReceipt(root) ?: return null
        fun text(key: String) = fields.getValue(key).jsonPrimitive.also { require(it.isString) }.content
        val hash = text("sha256")
        val time = fields.getValue("installedAt").jsonPrimitive
        require(!time.isString && (time.longOrNull ?: 0L) > 0)
        require(text("version") == version && hash in archives)
        "$hash-$time"
    }.getOrNull()
}
