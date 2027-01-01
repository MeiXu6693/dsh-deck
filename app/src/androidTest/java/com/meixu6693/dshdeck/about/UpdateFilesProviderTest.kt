package com.meixu6693.dshdeck.about

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFilesProviderTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val authority = "${app.packageName}.updatefiles"

    @Test fun onlyInternalUpdatesAreReadableAndTheProviderRejectsWrites() {
        val files = ApkUpdateFiles(app.filesDir) { app.cacheDir.resolve("secondary/Download") }
        val folder = checkNotNull(files.directory(viaApp = true))
        folder.mkdirs()
        val apk = File.createTempFile("update-", ".apk", folder)
        try {
            apk.writeText("verified")
            val uri = FileProvider.getUriForFile(app, authority, apk)
            assertEquals("content", uri.scheme)
            assertEquals(authority, uri.authority)
            assertEquals("verified", app.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() })
            assertThrows(SecurityException::class.java) { app.contentResolver.openFileDescriptor(uri, "rw")?.close() }
            assertEquals(0, app.contentResolver.delete(uri, null, null))
            assertTrue(apk.exists())
            val external = checkNotNull(files.directory(viaApp = false))
            for (outside in listOf(external, app.filesDir, app.filesDir.resolve("apk-updates-other"))) {
                assertThrows(IllegalArgumentException::class.java) {
                    FileProvider.getUriForFile(app, authority, outside.resolve(apk.name))
                }
            }
        } finally {
            apk.delete()
        }
    }

    @Test fun oldAppDownloadsAreDiscardedAndNewRecordsSurviveWithoutExternalStorage() {
        val key = "apk-update-test-${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(key, Context.MODE_PRIVATE)
        val volume = app.cacheDir.resolve(key)
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
            override fun getFilesDir(): File = volume.resolve("files")
            override fun getExternalFilesDir(type: String?): File? {
                assertEquals(Environment.DIRECTORY_DOWNLOADS, type)
                return volume.resolve("secondary/Download").takeIf { it.isDirectory }
            }
        }
        val url = "${DeckLinks.RELEASES}/download/v1.0.0/update.apk"
        val release = ReleaseInfo("1.0.0", "", "", null, "", url)
        val name = "update-${UUID.randomUUID()}.apk"
        val old = volume.resolve("secondary/Download/updates/$name")
        try {
            old.parentFile!!.mkdirs()
            old.writeText("old")
            ProxiedApkDownload.partial(old).writeText("part")
            val other = old.resolveSibling("other").apply { writeText("keep") }
            prefs.edit().putBoolean("viaApp", true).putString("file", name).putString("url", url).commit()
            assertEquals(DownloadPhase.Idle, ApkUpdater(context).state(release).phase)
            assertFalse(old.exists())
            assertFalse(ProxiedApkDownload.partial(old).exists())
            assertTrue(other.exists())
            volume.resolve("secondary").deleteRecursively()

            // 升级时旧卷已卸载，也不能让旧记录阻止下一次下载。
            prefs.edit().putBoolean("viaApp", true).putString("file", name).putString("url", url).commit()
            assertEquals(DownloadPhase.Idle, ApkUpdater(context).state(release).phase)

            val target = context.filesDir.resolve("apk-updates/$name")
            target.parentFile!!.mkdirs()
            target.writeText("new")
            prefs.edit().putBoolean("internal", true).putString("file", name).putString("url", url).commit()
            val updater = ApkUpdater(context)
            assertEquals(DownloadPhase.Ready, updater.state(release).phase)
            updater.cancel()
            assertFalse(target.exists())
            assertEquals(DownloadPhase.Idle, updater.state(release).phase)
        } finally {
            app.deleteSharedPreferences(key)
            volume.deleteRecursively()
        }
    }
}
