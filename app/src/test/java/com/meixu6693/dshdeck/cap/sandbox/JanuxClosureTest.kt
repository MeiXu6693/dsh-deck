package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JanuxClosureTest {
    private val manifest = File("src/janux/assets/janux/closure.json").readText()
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root
    private val store by lazy { folder.newFolder("r.new") }
    private val guest by lazy { JanuxRuntime(File(root, "unused"), File(root, "r"), JVM_GATE) }

    private fun fixture(vararg bodies: String) = JanuxClosure(buildJsonArray {
        bodies.forEachIndexed { index, body ->
            val bytes = body.encodeToByteArray()
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            add(buildJsonObject {
                put("sha256", sha)
                put("info", "StorePath: /nix/store/${index.toString().padStart(32, '0')}-pkg$index\n" +
                    "URL: nar/${sha.take(52)}.nar.xz\nFileSize: ${bytes.size}\nSig: cache.nixos.org-1:fixture\n")
            })
        }
    }.toString())

    private fun part(item: JanuxClosure.Item) = File(root, "nix-${item.digest}.part")

    private fun Request.reply(body: String, range: String? = null) = Response.Builder()
        .request(this).protocol(Protocol.HTTP_1_1).code(if (range == null) 200 else 206)
        .apply { if (range != null) header("Content-Range", range) }
        .message("OK").body(body.toResponseBody()).build()

    @Test fun signedClosureCoversAllBootstrapRoots() {
        val paths = JanuxClosure(manifest).items
        assertEquals(31, paths.size)
        assertEquals(52_189_089L, paths.sumOf { it.bytes })
        assertEquals(paths.size, paths.map { it.url }.toSet().size)
        for (item in paths) {
            assertEquals(3, item.sources.distinct().size)
            assertTrue(item.sources.all { it.startsWith("https://") && it.endsWith("/" + item.url) })
            assertEquals("https://cache.nixos.org/" + item.url, item.sources.last())
        }
        val script = File("src/main/java/com/meixu6693/dshdeck/cap/sandbox/JanuxBootstrap.kt").readText()
        val roots = Regex("/nix/store/([a-z0-9]{32}-[a-zA-Z0-9._+-]+)").findAll(script)
            .map { it.groupValues[1] }.toSet()
        assertEquals(5, roots.size)
        assertTrue(paths.map { it.store }.containsAll(roots))
    }

    @Test fun unsafePathsAndUnsignedRecordsFailBeforeAnyDownload() {
        val (first, second) = JanuxClosure(manifest).items
        for (changed in listOf(
            manifest.replaceFirst("URL: nar/", "URL: nar/../"),
            manifest.replaceFirst("StorePath: /nix/store/", "StorePath: /tmp/"),
            manifest.replaceFirst("Sig: cache.nixos.org-1:", "Sig: other:"),
            manifest.replaceFirst("References: ", "References: missing "),
            manifest.replace(second.digest, first.digest),
            manifest.replace(second.url, first.url),
            manifest.replace(second.store.take(32), first.store.take(32)),
        )) assertThrows(IllegalArgumentException::class.java) { JanuxClosure(changed) }
    }

    @Test fun twoDownloadsShareOneRankingAndOneWriterPerArchive() = runBlocking {
        val bodies = listOf("first", "second", "first", "third")
        val closure = fixture(*bodies.toTypedArray())
        val contents = closure.items.map { it.url }.zip(bodies).toMap()
        val probes = AtomicInteger()
        val downloads = AtomicInteger()
        val concurrent = AtomicInteger()
        val both = CountDownLatch(2)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            if (request.header("Range") != null) {
                probes.incrementAndGet()
                request.reply("short sample")
            } else {
                downloads.incrementAndGet()
                assertTrue(concurrent.incrementAndGet() <= 2)
                both.countDown()
                assertTrue(both.await(5, TimeUnit.SECONDS))
                concurrent.decrementAndGet()
                request.reply(contents.entries.single { request.url.encodedPath.endsWith(it.key) }.value)
            }
        }.build()
        val writing = AtomicInteger()
        val singleWriter = object : GuestRuntime by guest {
            override fun writeVerifiedArchive(store: File, path: String, archive: File, bytes: Long, sha256: String) {
                assertEquals(1, writing.incrementAndGet())
                try {
                    guest.writeVerifiedArchive(store, path, archive, bytes, sha256)
                } finally {
                    writing.decrementAndGet()
                }
            }
        }
        closure.stage(root, store, singleWriter, client) {}
        assertEquals(3, probes.get())
        assertEquals(3, downloads.get())
        for (item in closure.items) {
            assertEquals(contents[item.url], File(store, "tmp/deck-cache/${item.url}").readText())
            assertEquals(item.info, File(store, "tmp/deck-cache/${item.store.take(32)}.narinfo").readText())
            assertTrue(part(item).exists())
        }
        val retry = fixture(*bodies.toTypedArray())
        retry.stage(root, store, guest, client) { error("Complete cache should not request network") }
        retry.clear(root)
        assertTrue(retry.items.none { part(it).exists() })
    }

    @Test fun aBadResumedDigestRestartsOnAnotherMirror() = runBlocking {
        val closure = fixture("good")
        val item = closure.items.single()
        part(item).writeText("g")
        val hosts = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            when (request.header("Range")) {
                "bytes=1-" -> {
                    hosts += request.url.host
                    request.reply("bad", "bytes 1-3/4")
                }
                null -> {
                    hosts += request.url.host
                    request.reply("good")
                }
                else -> request.reply("sample")
            }
        }.build()
        closure.stage(root, store, guest, client) {}
        assertEquals(2, hosts.distinct().size)
        assertEquals("good", part(item).readText())
        assertEquals("good", File(store, "tmp/deck-cache/${item.url}").readText())
    }

    @Test fun localFailurePreservesTheDownloadedArchiveForOfflineRetry() {
        val closure = fixture("good")
        val item = closure.items.single()
        part(item).writeText("baad")
        val downloads = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().header("Range") == null) downloads.incrementAndGet()
            chain.request().reply("good")
        }.build()
        val failing = object : GuestRuntime by guest {
            override fun writeVerifiedArchive(store: File, path: String, archive: File, bytes: Long, sha256: String) {
                if (archive.readText() == "good") throw IOException("disk full")
                guest.writeVerifiedArchive(store, path, archive, bytes, sha256)
            }
        }
        val failure = assertThrows(IOException::class.java) {
            runBlocking { closure.stage(root, store, failing, client) {} }
        }
        assertEquals("disk full", failure.message)
        assertEquals(1, downloads.get())
        assertEquals("good", part(item).readText())
        assertFalse(File(store, "tmp/deck-cache/${item.url}").exists())
        runBlocking { closure.stage(root, store, guest, client) { error("offline") } }
    }

    @Test fun linkedCacheFileIsRejectedBeforeAnyNetworkAccess() {
        val closure = fixture("good")
        val target = folder.newFile("target").apply { writeText("good") }
        Files.createSymbolicLink(part(closure.items.single()).toPath(), target.toPath())
        assertThrows(IOException::class.java) {
            runBlocking { closure.stage(root, store, guest, OkHttpClient()) { error("offline") } }
        }
        assertEquals("good", target.readText())
    }

    @Test fun cancellationAbortsABlockedTransfer() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CountDownLatch(1)
        val requests = AtomicInteger()
        val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) = cancelled.countDown()
        }).addInterceptor {
            requests.incrementAndGet()
            started.complete(Unit)
            assertTrue(cancelled.await(5, TimeUnit.SECONDS))
            throw IOException("cancelled")
        }.build()
        val job = launch(Dispatchers.IO) {
            transferJanuxArchive(client, listOf("https://example.invalid/nar"), File(root, "a.part"), 4, {}, {}) {}
        }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()
        assertEquals(0L, cancelled.count)
        assertEquals(1, requests.get())
    }
}
