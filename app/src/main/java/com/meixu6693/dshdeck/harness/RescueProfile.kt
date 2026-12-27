package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Only the original Web profile and the inherited home patch can be repaired. */
internal enum class RescueFile(val path: String) {
    Plugins("/opt/deck-dsh-home/profiles/web/package.json"),
    Web("/opt/deck-dsh-home/profiles/web/cordis.patch.yml"),
    Home("/opt/deck-dsh-home/cordis.patch.yml");

    val backup get() = path.substringBeforeLast('/') + "/.deck-before-rescue-" + path.substringAfterLast('/')
}

internal data class RescueDocument(val text: String, val revision: String)

/** DSH replaces the named target on every --from-default-profile launch.
 * Use a private name per install. Never pass the user's 'web' profile here. */
internal object RescueProfile {
    private const val PATCH = "deck-rescue.yml"

    fun arguments(root: String, slot: UUID) = listOf(
        "/usr/bin/node", "$root/node_modules/@deepseek-ai/dsh/lib/bin.js",
        "--profile", "deck-rescue-$slot", "--from-default-profile", "web",
        "--patch", "${AndroidSandbox.HARNESS_CONFIG}/$PATCH",
        "--host", "127.0.0.1", "--port", "0", "--no-open",
    )

    fun slot(context: Context): UUID {
        val prefs = context.getSharedPreferences("deck-recovery", Context.MODE_PRIVATE)
        return prefs.getString("slot", null)?.let(UUID::fromString)
            ?: UUID.randomUUID().also { check(prefs.edit().putString("slot", it.toString()).commit()) }
    }

    suspend fun environment(context: Context, root: String, slot: UUID): Map<String, String> {
        val env = HarnessHost.Profile.Web.environment(root, true, emptyMap())
        // A home-level patch applies to *every* upstream profile. Isolate just that
        // case; otherwise the normal session store and account stay available.
        val inherited = try {
            DshHomeStores.get(context).readRescueFile(RescueFile.Home).text.isNotBlank()
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            true
        }
        if (!inherited) return env
        val home = "/opt/deck-dsh-home/.deck-rescue-$slot"
        return env + mapOf("DSH_HOME" to home, "DECK_ATTACHMENT_HOME" to home)
    }

    fun overlay(context: Context): Map<String, ByteArray> {
        val patch = context.assets.open("harness/$PATCH").bufferedReader().use { it.readText() }
        return buildMap {
            put(PATCH, patch.replace("__DECK_CONFIG__", AndroidSandbox.HARNESS_CONFIG).encodeToByteArray())
            for (file in listOf("manifest.json", "host.mjs", "client.js")) {
                val name = if (file == "manifest.json") "package.json" else file
                put("rescue/$name", context.assets.open("harness/rescue/$file").use { it.readBytes() })
            }
        }
    }
}
