package com.meixu6693.dshdeck.harness

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Seeds Deck's "off by default, still toggleable" plugin rows into the profile's
 * user patch layer (`profiles/<id>/cordis.patch.yml`).
 *
 * The command-line overlay (`--patch deck-web.yml`) is applied *after* the user
 * layer, so a `disabled: true` row there is permanent: the DSH plugin page writes
 * to the user layer and can never beat it. These defaults therefore live in the
 * same layer the plugin manager edits. The first host start writes them once; from
 * then on the user's own choice in the plugin page wins, even if that choice
 * removes the row again.
 *
 * A row is only added when the id is absent, and every handled id is remembered in
 * SharedPreferences: DSH deletes the row when the user switches a plugin back to
 * its bundle default, and re-seeding it on the next start would silently undo that.
 *
 * `client-hmr` is intentionally not in [DEFAULT_OFF]: it must stay hard-disabled
 * in `deck-web.yml` because DSH 0.3.0-rc.3 includes bundle `ctimeMs` in its plugin
 * revision. Appine can change ctime alone (for example through hard links), which
 * makes HMR swap plugins in place and can blank the running WebView; keeping it
 * out of the user-editable layer prevents the plugin page from turning it back on.
 * Plugin changes consequently require an explicit page reload or host restart.
 */
internal object HarnessPluginDefaults {
    private const val PREFS = "harness-plugin-defaults"

    /** Shipped off, but the user may enable it in the DSH plugin page. */
    private val DEFAULT_OFF = listOf("workspace-changes", "ui-deliverables")

    fun seed(context: Context, home: File, profileId: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = "seeded:$profileId"
        val seeded = prefs.getStringSet(key, emptySet()).orEmpty()
        val pending = DEFAULT_OFF.filterNot { it in seeded }
        if (pending.isEmpty()) return
        val profile = File(home, "profiles/$profileId")
        if (!profile.isDirectory) return
        val patch = File(profile, "cordis.patch.yml")
        val text = if (patch.isFile) patch.readText() else ""
        val missing = pending.filterNot { hasRow(text, it) }
        if (missing.isNotEmpty()) {
            val builder = StringBuilder(if (text.trim() == "[]") "" else text)
            if (builder.isNotEmpty() && !builder.endsWith("\n")) builder.append('\n')
            for (id in missing) builder.append("- id: ").append(id).append('\n').append("  disabled: true\n")
            writeAtomically(patch, builder.toString())
        }
        prefs.edit().putStringSet(key, seeded + pending).apply()
    }

    /** Top-level rows only: a nested `id` inside an insert block would not address the entry. */
    private fun hasRow(text: String, id: String): Boolean =
        Regex("(?m)^-\\s*id:\\s*" + Regex.escape(id) + "\\s*$").containsMatchIn(text)

    private fun writeAtomically(file: File, text: String) {
        val tmp = File(file.parentFile, ".${file.name}.tmp")
        tmp.writeText(text)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
