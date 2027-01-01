package com.meixu6693.dshdeck.remote

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Only the main process keeps the association between a verified site and
 * its private WebView directory. Neither the address nor cookies belong here.
 */
internal class RemoteBrowserProfiles(private val context: Context) {
    private val saved = context.getSharedPreferences("deck-browser-profiles", Context.MODE_PRIVATE)

    fun directory(site: OfficialAddress?): String {
        if (site != null) saved.getString(site.id, null)?.let { return checked(it, true) }
        return (if (site == null) "deck_visit_" else "deck_site_") + UUID.randomUUID()
    }

    fun verified(site: OfficialAddress, suffix: String) {
        saved.edit().putString(site.id, checked(suffix, true)).apply()
    }

    fun forget(id: String) {
        OfficialAddress.profileFor(id)
        val suffix = saved.getString(id, null) ?: return
        // Revoke the association before cleanup. A busy or read-only directory
        // can be retried later but must never be reopened after a trust reset.
        check(saved.edit().remove(id).commit())
        remove(checked(suffix, true))
    }

    fun prune() {
        val keep = saved.all.values.toSet()
        for ((root, prefix) in roots()) {
            for (name in root.list().orEmpty()) {
                if (!name.startsWith(prefix)) continue
                val suffix = name.removePrefix(prefix)
                if (suffix !in keep && owned.matches(suffix)) removeDirectory(File(root, name))
            }
        }
    }

    private fun roots() = listOf(context.dataDir to "app_webview_", context.cacheDir to "WebView_")

    private fun remove(suffix: String) {
        for ((root, prefix) in roots()) removeDirectory(File(root, prefix + suffix))
    }

    companion object {
        private val owned = Regex("deck_(?:site|visit)_[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")

        fun checked(suffix: String, official: Boolean): String {
            require(owned.matches(suffix) && suffix.startsWith("deck_site_") == official)
            return suffix
        }

        // Files.walk does not follow symlinks. Limit deletion to our own
        // randomly named directories, never the default or Janux profile.
        private fun removeDirectory(dir: File) {
            runCatching {
                Files.walk(dir.toPath()).use { files ->
                    files.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            }
        }
    }
}
