package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import com.meixu6693.dshdeck.net.MirrorDownload
import com.meixu6693.dshdeck.settings.NetProxyStore
import io.github.mthli.appine.Native
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/** Only for existing Appine installations. Never take an executable path or a URL from the WebView. */
internal object LegacyAppine {
    private val lock = Mutex()
    private const val SIZE = BuildConfig.APPINE_BYTES
    private const val SHA = BuildConfig.APPINE_SHA

    fun directory(context: Context) = File(context.noBackupFilesDir, "legacy-$SHA")

    private const val RETIRED = ".deck-retired-appine"

    suspend fun remove(context: Context) = lock.withLock {
        GuestBackend.detachAppine(context, File(context.filesDir, RETIRED))
        deleteRetired(context)
    }

    /** A process death during deletion must not make a partially deleted store selectable. */
    suspend fun finishRemoval(context: Context) = lock.withLock {
        if (GuestBackend.selected == GuestBackend.Janux &&
            Files.isDirectory(File(context.filesDir, RETIRED).toPath(), LinkOption.NOFOLLOW_LINKS)) {
            deleteRetired(context)
        }
    }

    private fun deleteRetired(context: Context) {
        val engine = directory(context)
        if (Files.isDirectory(engine.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            AndroidFdSys.gate.deleteTree(context.noBackupFilesDir, engine.name)
        }
        AndroidFdSys.gate.deleteTree(context.filesDir, RETIRED)
    }

    private fun verified(file: File): Boolean =
        Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && !file.canWrite() &&
            file.length() == SIZE && WorkspacePaths.sha256File(file) == SHA

    // Called only before any Appine JNI method in the new process. Fail closed on missing or corrupt bytes.
    fun load(context: Context): Boolean = runCatching {
        val dir = directory(context)
        val file = File(dir, GuestBackend.Appine.library)
        check(Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS) && verified(file))
        Native.load(file.absolutePath)
        true
    }.getOrDefault(false)

    suspend fun prepare(context: DeckApp, progress: (Int) -> Unit) = lock.withLock {
        check(GuestBackend.switchTarget(context) == GuestBackend.Appine)
        val dir = directory(context)
        check(dir.mkdir() || Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
        val file = File(dir, GuestBackend.Appine.library)
        if (verified(file)) return@withLock
        val part = File(dir, "download.part")
        check(!Files.isSymbolicLink(part.toPath()))
        val pin = RuntimeArchive(part, SIZE, SHA)
        if (!pin.verified()) {
            val builder = OkHttpClient.Builder().followSslRedirects(false).callTimeout(180, TimeUnit.SECONDS)
            val client = if (NetProxyStore.get(context).get().isBlank()) builder.build() else NetProxy.shared.client(builder)
            val sources = MirrorRoute.candidates(BuildConfig.APPINE_URL, context.updateMirrors.snapshot())
                .filter { it.startsWith("https://") }
            MirrorDownload.transfer(
                client, sources, "Deck/Appine",
                target = { MirrorDownload.Target(part, SIZE) },
                verify = { if (!pin.verified()) throw IOException("Invalid Appine engine") },
                allowed = { check(SandboxState.get(context).networkAllowed) },
            ) { progress((it.bytes * 100 / SIZE).toInt().coerceIn(0, 100)) }
        }
        currentCoroutineContext().ensureActive()
        check(part.setReadOnly() && verified(part))
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Unit
    }
}
