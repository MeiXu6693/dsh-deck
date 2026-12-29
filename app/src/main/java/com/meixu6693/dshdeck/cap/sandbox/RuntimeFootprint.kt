package com.meixu6693.dshdeck.cap.sandbox

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import android.system.OsConstants
import com.meixu6693.dshdeck.core.workspace.OpenFd
import com.meixu6693.dshdeck.harness.HarnessRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/** Opt-in dev measurement via dumpsys. Never export paths, file names or contents. */
internal object RuntimeFootprint {
    private var job: Job? = null
    @Volatile private var report: String? = null

    @Synchronized
    fun poll(app: Context, scope: CoroutineScope): String {
        report?.let { report = null; return it }
        if (job?.isActive != true) job = scope.launch(Dispatchers.IO) {
            report = runCatching { Counter(HarnessRuntime(app).selection?.id).measure(app) }
                .getOrDefault("deck-storage unavailable")
        }
        return "deck-storage pending"
    }

    private class Bucket(var bytes: Long = 0, var count: Int = 0)
    private class Counter(private val active: String?) {
        private val sizes = mutableMapOf<String, Bucket>()
        private val links = mutableSetOf<Pair<Long, Long>>()
        private var skipped = 0
        private var entries = 0
        private var releases = 0

        suspend fun measure(app: Context): String {
            AndroidFdSys.openRoot(app.dataDir).use { walk(it, "", 0) }
            val stats = runCatching {
                app.getSystemService(StorageStatsManager::class.java)
                    .queryStatsForUid(StorageManager.UUID_DEFAULT, Process.myUid())
            }.getOrNull()
            return buildString {
                appendLine("deck-storage blocksBytes=${sizes.values.sumOf { it.bytes }} entries=$entries skipped=$skipped releases=$releases")
                if (stats != null) appendLine("deck-storage packageBytes=${stats.appBytes} dataBytes=${stats.dataBytes} cacheBytes=${stats.cacheBytes}")
                sizes.entries.sortedByDescending { it.value.bytes }.forEach { (key, value) ->
                    appendLine("deck-storage $key bytes=${value.bytes} count=${value.count}")
                }
            }
        }

        private suspend fun walk(dir: OpenFd, prefix: String, depth: Int) {
            if (depth >= 96 || entries >= 1_000_000) { skipped++; return }
            for (name in AndroidFdSys.list(dir)) {
                coroutineContext.ensureActive()
                if (++entries > 1_000_000) { skipped++; return }
                try {
                    val stat = AndroidFdSys.diskStat(dir, name)
                    val directory = OsConstants.S_ISDIR(stat.st_mode)
                    if (!directory && stat.st_nlink > 1 && !links.add(stat.st_dev to stat.st_ino)) continue
                    val path = prefix + name
                    val bucket = sizes.getOrPut(category(path)) { Bucket() }
                    bucket.bytes += stat.st_blocks * 512L
                    bucket.count++
                    if (directory) {
                        if (prefix == "no_backup/j/r/opt/deck-releases/") releases++
                        AndroidFdSys.openDir(dir, name, false).use { walk(it, "$path/", depth + 1) }
                    }
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) { skipped++ }
            }
        }

        private fun category(path: String): String {
            if (!path.startsWith("no_backup/j/r/")) return when {
                path.startsWith("files/sandbox/") -> "appine"
                path.startsWith("no_backup/j/work/") -> workspace(path.removePrefix("no_backup/j/work/"))
                path.startsWith("no_backup/j/") -> "januxStaging"
                path.startsWith("app_webview") -> "webview"
                path.startsWith("cache/") -> "androidCache"
                path.startsWith("code_cache/") -> "codeCache"
                path.startsWith("files/") -> "appFiles"
                else -> "appOther"
            }
            val p = path.removePrefix("no_backup/j/r/")
            return when {
                p.startsWith("opt/deck-releases/") -> {
                    val release = p.removePrefix("opt/deck-releases/")
                    if (release.substringBefore('/') != active) return "otherReleases"
                    val rel = release.substringAfter('/', "")
                    when {
                        rel.startsWith("node_modules/@deepseek-ai/") -> "dsh"
                        rel.startsWith("node_modules/pnpm/") -> "pnpm"
                        rel.startsWith("node_modules/") -> "dependencies"
                        rel.startsWith(".check/") || rel.startsWith(".home/") -> "installHome"
                        else -> "installTools"
                    }
                }
                p.startsWith("opt/deck-dsh-home/") -> when {
                    "/node_modules/" in p -> "profileDependencies"
                    "/.local/share/pnpm/" in p -> "profileStore"
                    "/.cache/" in p || "/.npm/" in p -> "profileCache"
                    "/sessions/" in p -> "sessions"
                    else -> "dshHome"
                }
                p.startsWith("var/cache/deck-npm/") -> "npmCache"
                p.startsWith("var/cache/deck-web/") -> "webCompileCache"
                p.startsWith("var/cache/") -> "systemCache"
                p.startsWith("nix/") -> "nix"
                p.startsWith("usr/") -> "alpine"
                p.startsWith("tmp/") -> "guestTemp"
                p.startsWith("workspace/") -> workspace(p.removePrefix("workspace/"))
                p.startsWith("root/") -> "guestHome"
                else -> "runtimeOther"
            }
        }

        private fun workspace(path: String) = when {
            path.startsWith(".local/share/pnpm/") -> "pnpmStore"
            path.startsWith(".cache/") || path.startsWith(".npm/") -> "workspaceCache"
            "/node_modules/" in path -> "workspaceDependencies"
            else -> "workspace"
        }
    }
}
