package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.sandbox.ArchiveMismatchException
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.net.MirrorDownload
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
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
    // Multiple store paths can share a NAR. Each .part and destination must have just one writer.
    private val archives = items.groupBy { it.digest }.values.toList()

    init {
        val stores = items.map { it.store }.toSet()
        require(items.isNotEmpty() && stores.size == items.size && items.all { stores.containsAll(it.references) })
        require(stores.map { it.take(32) }.toSet().size == stores.size) // unique .narinfo paths
        require(archives.all { group -> group.all { it.url == group.first().url && it.bytes == group.first().bytes } })
        require(archives.map { it.first().url }.toSet().size == archives.size)
    }

    suspend fun stage(
        root: File, store: File, guest: GuestRuntime, client: OkHttpClient, allowed: () -> Unit,
    ) = coroutineScope {
        ensureActive()
        val target = "/tmp/deck-cache"
        guest.writeFile(store, "$target/nix-cache-info", "StoreDir: /nix/store\nWantMassQuery: 1\nPriority: 40\n".encodeToByteArray(), 420)
        val progress = JanuxArchiveProgress(archives.sumOf { it.first().bytes }, items.size)
        val mirrors = Mirrors(client)
        val writer = Any()
        val next = AtomicInteger()
        List(minOf(2, archives.size)) {
            async(Dispatchers.IO) {
                while (true) {
                    ensureActive()
                    val records = archives.getOrNull(next.getAndIncrement()) ?: break
                    val entry = records.first()
                    val part = file(root, entry)
                    checkArchiveFile(part)

                    // Verify while copying to a private temporary file. Only a digest mismatch
                    // should discard an otherwise complete download and try another mirror.
                    fun publish() = synchronized(writer) {
                        ensureActive()
                        guest.writeVerifiedArchive(store, "$target/${entry.url}", part, entry.bytes, entry.digest)
                        for (record in records) {
                            ensureActive()
                            guest.writeFile(store, "$target/${record.store.take(32)}.narinfo", record.info.encodeToByteArray(), 420)
                        }
                    }
                    val cached = part.length() == entry.bytes && try {
                        publish()
                        true
                    } catch (_: ArchiveMismatchException) {
                        part.delete()
                        false
                    }
                    if (!cached) mirrors.fetch(entry, part, allowed, progress, ::publish)
                    progress.completed(entry, records.size)
                }
            }
        }.awaitAll()
        Unit
    }

    private inner class Mirrors(private val client: OkHttpClient) {
        private val mutex = Mutex()
        private var order = emptyList<String>()

        suspend fun fetch(
            entry: Item, part: File, allowed: () -> Unit, progress: JanuxArchiveProgress, publish: () -> Unit,
        ) {
            var writeFailure: Exception? = null
            val used = try {
                val routes = mutex.withLock {
                    if (order.isEmpty()) {
                        allowed()
                        val sample = items.maxBy { it.bytes }
                        order = MirrorDownload.rank(client, sample.sources, "Deck/Janux")
                            .map { it.removeSuffix("/" + sample.url) }
                    }
                    order
                }
                val sources = entry.sources.sortedBy { routes.indexOf(it.removeSuffix("/" + entry.url)) }
                transferJanuxArchive(client, sources, part, entry.bytes, verify = {
                    try {
                        publish()
                    } catch (bad: ArchiveMismatchException) {
                        throw bad
                    } catch (failure: Exception) {
                        // MirrorDownload deletes the part on verification errors. A local write
                        // failure must instead keep it and stop without trying another mirror.
                        writeFailure = failure
                    }
                }, allowed = allowed) { progress.receiving(entry, it) }
            } catch (failure: IOException) {
                throw RuntimeDownloadFailure("Nix download failed: ${entry.store.drop(33)}", failure)
            }
            writeFailure?.let { throw it }
            val first = used.removeSuffix("/" + entry.url)
            mutex.withLock { order = listOf(first) + (order - first) }
        }
    }

    fun clear(root: File) = archives.forEach { file(root, it.first()).delete() }
    private fun file(root: File, item: Item) = File(root, "nix-${item.digest}.part")
}

internal fun checkArchiveFile(file: File) {
    val path = file.toPath()
    if (!Files.notExists(path, NOFOLLOW_LINKS) && !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
        throw IOException("Expected a regular archive file")
    }
}

/** Blocked OkHttp reads must also stop on cancellation, including when the other worker fails. */
internal suspend fun transferJanuxArchive(
    client: OkHttpClient, sources: List<String>, file: File, bytes: Long, verify: () -> Unit,
    allowed: () -> Unit, progress: (MirrorDownload.Progress) -> Unit,
): String = coroutineScope {
    val active = AtomicReference<Call?>()
    val guard = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            active.get()?.cancel()
        }
    }
    try {
        MirrorDownload.transfer(
            client, sources, "Deck/Janux",
            target = { MirrorDownload.Target(file, bytes) },
            verify = { verify() },
            allowed = {
                ensureActive()
                allowed()
                checkArchiveFile(file)
            },
            onCall = { call ->
                active.set(call)
                // The cancellation guard may already have run before this call was registered.
                ensureActive()
            },
            progress = progress,
        )
    } catch (failure: IOException) {
        // OkHttp can unblock before cancellation reaches MirrorDownload's nested scope.
        ensureActive()
        throw failure
    } finally {
        active.set(null)
        guard.cancel()
    }
}

/** A retry replaces its previous offset. Count a package only after the verified write. */
internal class JanuxArchiveProgress(
    private val total: Long, private val packages: Int,
    private val report: (RuntimeProgress) -> Unit = RuntimePreparer::report,
) {
    private val active = mutableMapOf<String, MirrorDownload.Progress>()
    private var verified = 0L
    private var complete = 0

    @Synchronized
    fun receiving(entry: JanuxClosure.Item, progress: MirrorDownload.Progress) {
        active[entry.digest] = progress
        emit(entry, progress.host)
    }

    @Synchronized
    fun completed(entry: JanuxClosure.Item, count: Int) {
        active.remove(entry.digest)
        verified += entry.bytes
        complete += count
        emit(entry, null)
    }

    private fun emit(entry: JanuxClosure.Item, host: String?) {
        val received = verified + active.values.sumOf { it.bytes }
        report(RuntimeProgress(
            stage = RuntimeStage.FETCH, currentPackage = entry.store.drop(33),
            packagesDone = complete, packagesTotal = packages,
            percent = if (complete == packages) 100 else (received * 100 / total).toInt().coerceAtMost(99),
            mirror = host, receivedBytes = received, totalBytes = total,
            bytesPerSecond = active.values.sumOf { it.speed },
        ))
    }
}
