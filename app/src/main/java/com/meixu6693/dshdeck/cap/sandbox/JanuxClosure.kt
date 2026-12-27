package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.net.MirrorDownload
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient

/** Signed Nix metadata is pinned in the APK. Keep partial downloads outside the candidate rootfs. */
internal class JanuxClosure(manifest: String) {
    internal class Item(val info: String, val digest: String) {
        private fun field(key: String) = info.lineSequence().single { it.startsWith("$key: ") }.substringAfter(": ")
        val store = field("StorePath").removePrefix("/nix/store/")
        val url = field("URL")
        val bytes = field("FileSize").toLong()
        val sources get() = MirrorRoute.candidates(
            "${DownloadMirror.NIX_OFFICIAL}/$url", policy = MirrorRoute.Policy.NixStore,
        )
        val references = info.lineSequence().singleOrNull { it.startsWith("References: ") }
            ?.removePrefix("References: ").orEmpty().split(' ').filter(String::isNotEmpty)

        init {
            require(field("StorePath") == "/nix/store/$store" && store.matches(Regex("[a-z0-9]{32}-[A-Za-z0-9+._-]+")))
            require(url.matches(Regex("nar/[a-z0-9]{52}[.]nar[.](xz|zst|bz2)")))
            require(digest.matches(Regex("[0-9a-f]{64}")) && bytes in 1..(64L shl 20))
            require(field("Sig").startsWith("cache.nixos.org-1:"))
        }
    }

    val items = Json.parseToJsonElement(manifest).jsonArray.map {
        val fields = it.jsonObject
        Item(fields.getValue("info").jsonPrimitive.content, fields.getValue("sha256").jsonPrimitive.content)
    }
    private val total = items.sumOf { it.bytes }

    init {
        val stores = items.map { it.store }.toSet()
        require(items.isNotEmpty() && stores.size == items.size && items.all { stores.containsAll(it.references) })
    }

    suspend fun stage(
        root: File, store: File, guest: GuestRuntime, client: OkHttpClient, allowed: () -> Unit,
    ) {
        val target = "/tmp/deck-cache"
        guest.writeFile(store, "$target/nix-cache-info", "StoreDir: /nix/store\nWantMassQuery: 1\nPriority: 40\n".encodeToByteArray(), 420)
        // Probe once for the whole closure. A fully cached install stays offline.
        var order: List<String>? = null
        var received = 0L
        for ((index, entry) in items.withIndex()) {
            allowed()
            val part = file(root, entry)
            val archive = RuntimeArchive(part, entry.bytes, entry.digest)
            if (!archive.verified()) {
                try {
                    if (order == null) {
                        val sample = items.maxBy { it.bytes }
                        order = MirrorDownload.rank(client, sample.sources, "Deck/Janux")
                            .map { it.removeSuffix("/" + sample.url) }
                    }
                    val routes = order
                    val sources = entry.sources.sortedBy { routes.indexOf(it.removeSuffix("/" + entry.url)) }
                    val used = MirrorDownload.transfer(
                        client, sources, "Deck/Janux",
                        target = { MirrorDownload.Target(part, entry.bytes) },
                        verify = { if (!archive.verified()) throw IOException("Nix archive digest mismatch") },
                        allowed = allowed,
                    ) { progress ->
                        val done = received + progress.bytes
                        RuntimePreparer.report(RuntimeProgress(
                            stage = RuntimeStage.FETCH, currentPackage = entry.store.drop(33),
                            packagesDone = index + 1, packagesTotal = items.size,
                            percent = (done * 100 / total).toInt(), mirror = progress.host,
                            receivedBytes = done, totalBytes = total, bytesPerSecond = progress.speed,
                        ))
                    }
                    // Reuse a working alternative for following files without losing the fallbacks.
                    val first = used.removeSuffix("/" + entry.url)
                    order = listOf(first) + (routes - first)
                } catch (failure: IOException) {
                    throw RuntimeDownloadFailure("Nix download failed: ${entry.store.drop(33)}", failure)
                }
            }
            guest.writeFile(store, "$target/${entry.url}", part.readBytes(), 420)
            guest.writeFile(store, "$target/${entry.store.take(32)}.narinfo", entry.info.encodeToByteArray(), 420)
            received += entry.bytes
        }
    }

    fun clear(root: File) = items.forEach { file(root, it).delete() }
    private fun file(root: File, item: Item) = File(root, "nix-${item.digest}.part")
}
