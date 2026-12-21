package com.meixu6693.dshdeck.harness

import android.content.pm.PackageManager
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Identity only. DSH owns all approval decisions and their profile storage. */
internal object AndroidUseConsent {
    private val ephemeral = UUID.randomUUID().toString()
    fun interactive(admission: PhoneCallAdmission?, android: Boolean, web: Boolean, scheduled: Boolean) =
        android && web && !scheduled && admission?.androidUse == true &&
            admission.task?.startsWith("u.") == true && admission.valid()

    data class Identity(val id: String, val persistable: Boolean)

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    fun identity(pkg: String, user: Int, certificates: List<ByteArray>): Identity {
        val signers = certificates.map(::hash).sorted()
        val key = signers.joinToString(",").ifEmpty { ephemeral }
        return Identity(hash("deck.android.v1\u0000$user\u0000$pkg\u0000$key".toByteArray()), signers.isNotEmpty())
    }

    // Never use the primary user's signing data as proof of a work profile's identity.
    @Suppress("DEPRECATION")
    fun resolve(pm: PackageManager, currentUser: Int, pkg: String, user: Int): Identity {
        val certificates = if (user != currentUser) emptyList() else try {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners.orEmpty().map { it.toByteArray() }
        } catch (_: PackageManager.NameNotFoundException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        return identity(pkg, user, certificates)
    }

    fun apps(content: JsonObject, pm: PackageManager, currentUser: Int): JsonObject {
        val apps = content["apps"] as? JsonArray ?: return content
        val rows = apps.map { item ->
            val row = item as? JsonObject ?: return@map item
            val pkg = (row["package"] as? JsonPrimitive)?.content ?: return@map item
            val user = (row["user"] as? JsonPrimitive)?.intOrNull ?: currentUser
            val key = resolve(pm, currentUser, pkg, user)
            // The upstream selector distinguishes the same package in different Android profiles.
            val identified = if (user == 0 || "user" in row) row else JsonObject(row + ("user" to JsonPrimitive(user)))
            JsonObject(identified + ("cuaIdentity" to buildJsonObject {
                put("id", key.id)
                put("persistable", key.persistable)
            }))
        }
        return JsonObject(content + ("apps" to JsonArray(rows)))
    }

    fun matches(name: String, selected: String?, actual: Identity) =
        name in PhoneCapabilities.appTools && selected == actual.id
}
