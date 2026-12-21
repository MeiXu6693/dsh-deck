package com.meixu6693.dshdeck.chat

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal interface SharedUriReadAccess {
    fun persisted(uri: String): Boolean
    fun take(uri: String)
    fun release(uri: String)
}

internal class AndroidSharedUriReadAccess(private val resolver: ContentResolver) : SharedUriReadAccess {
    override fun persisted(uri: String): Boolean =
        resolver.persistedUriPermissions.any { it.isReadPermission && it.uri.toString() == uri }

    override fun take(uri: String) = resolver.takePersistableUriPermission(Uri.parse(uri), READ)

    override fun release(uri: String) = resolver.releasePersistableUriPermission(Uri.parse(uri), READ)

    private companion object { const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION }
}

/** Acquisitions and cleanup run under the enclosing draft store's lock. */
internal class SharedDraftGrants(private val dir: File, private val access: SharedUriReadAccess) {
    @Serializable
    private data class Grant(val uri: String, val owned: Boolean)

    fun retain(id: String, uri: String): Boolean {
        if (!uri.startsWith("content://")) return false
        val record = File(dir, id)
        if (record.exists()) return false
        return try {
            val persisted = access.persisted(uri)
            val owned = !persisted || records().any { read(it)?.let { grant -> grant.uri == uri && grant.owned } == true }
            dir.mkdirs()
            val temporary = File(dir, "$TEMP_PREFIX$id")
            // Record ownership before requesting the Android grant so startup can recover an interrupted acquisition.
            try {
                temporary.writeText(Json.encodeToString(Grant.serializer(), Grant(uri, owned)))
                Files.move(temporary.toPath(), record.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } finally {
                temporary.delete()
            }
            if (!persisted) access.take(uri)
            val retained = access.persisted(uri)
            if (!retained) discard(id)
            retained
        } catch (_: Exception) {
            discard(id)
            false
        }
    }

    // Keep an already accepted draft readable in the UI after the provider revokes a grant.
    // The normal workspace import will report the lost access if the user tries to send it.
    fun uri(id: String): String? = read(File(dir, id))?.uri

    fun discard(id: String) {
        val record = File(dir, id)
        val grant = read(record)
        if (grant != null && grant.owned &&
            records().none { it != record && read(it)?.uri == grant.uri }
        ) {
            val released = runCatching {
                if (access.persisted(grant.uri)) access.release(grant.uri)
            }
            if (released.isFailure) return
        }
        record.delete()
    }

    fun cleanup(keep: Set<String>) {
        dir.listFiles().orEmpty().filter { it.isFile }.forEach {
            if (it.name.startsWith(TEMP_PREFIX)) it.delete()
            else if (it.name !in keep) discard(it.name)
        }
        if (dir.list()?.isEmpty() == true) dir.delete()
    }

    private fun records() = dir.listFiles { file -> file.isFile && !file.name.startsWith(TEMP_PREFIX) }.orEmpty()

    private fun read(file: File): Grant? = if (file.isFile) {
        runCatching { Json.decodeFromString<Grant>(file.readText()) }.getOrNull()
    } else null

    private companion object { const val TEMP_PREFIX = ".pending-" }
}
