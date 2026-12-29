package com.meixu6693.dshdeck.cap.sandbox

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Environment
import com.meixu6693.dshdeck.cap.phone.shell.DeviceFilePolicy
import com.meixu6693.dshdeck.core.sandbox.GuestDirectory
import com.meixu6693.dshdeck.settings.AuthorizedDeviceDirectory
import com.meixu6693.dshdeck.settings.DeviceDirectoryAuthorizationSnapshot
import com.meixu6693.dshdeck.settings.DeviceDirectoryStore
import java.io.File
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/** Immutable grants for one DSH Web process. Never used by installers, SDK tasks or ACP. */
internal class NativeDirectoryMounts private constructor(
    private val grants: DeviceDirectoryAuthorizationSnapshot?,
    val access: Boolean,
    private val attempt: Long,
) {
    val revision get() = grants?.revision
    fun checkAccess() {
        if (grants?.directories?.isNotEmpty() == true && access != hasAccess()) retry()
    }
    var statuses: Map<String, String> = emptyMap()
        private set

    // The Android gate only sees the empty mount point. The listing lives outside
    // the private workspace, so snapshot/restore cannot copy or overwrite phone files.
    fun prepare(dirs: SandboxDirs): List<GuestDirectory> {
        val entries = grants?.directories.orEmpty()
        if (!access || entries.isEmpty()) return emptyList()
        return try {
            val user = android.os.Process.myUid() / 100000
            val shared = File("/storage/emulated/$user").canonicalFile
            val policy = DeviceFilePolicy.create(entries.map { it.path }.toTypedArray(), BooleanArray(entries.size) { true }, user)
            val relative = relativePaths(entries, user)
            val targets = mutableListOf<GuestDirectory>()
            statuses = entries.indices.associate { i ->
                val host = File(policy.roots[i].path)
                val grant = entries[i]
                val rel = relative[i]
                require(host == File(shared, rel))
                val status = when {
                    !host.isDirectory -> "not_found"
                    !host.canRead() || (grant.writable && !host.canWrite()) -> "denied"
                    else -> {
                        targets.add(GuestDirectory(host, "$PHONE_STORAGE_ROOT/$rel", grant.writable))
                        "ok"
                    }
                }
                grant.path to status
            }
            if (targets.isEmpty()) return emptyList()
            val point = PHONE_STORAGE_ROOT.drop(1)
            dirs.gate.mkdirs(dirs.rootfs, point)
            check(dirs.gate.list(dirs.rootfs, point).isEmpty())
            // Static binds do not add entries to readdir(). Only empty directories
            // live here. The Janux parent bind is read-only even for writable children.
            val view = "phone-view"
            dirs.gate.deleteTree(dirs.root, view)
            for (target in targets) dirs.gate.mkdirs(dirs.root, view + target.target.removePrefix(PHONE_STORAGE_ROOT))
            val mounts = listOf(GuestDirectory(File(dirs.root, view), PHONE_STORAGE_ROOT)) + targets
            // 旧版 App 兼容：仅复用旧安装留下的空挂载点；既不创建旧目录，也不覆盖私人文件。
            // Both names have the same read-only parent and identical per-folder grants.
            val old = OLD_PHONE_STORAGE_ROOT
            val legacy = runCatching {
                old.substringAfterLast('/') in dirs.gate.list(dirs.rootfs, "workspace") &&
                    dirs.gate.list(dirs.rootfs, old.drop(1)).isEmpty()
            }.getOrDefault(false)
            if (!legacy) mounts else mounts + mounts.map {
                it.copy(target = old + it.target.removePrefix(PHONE_STORAGE_ROOT))
            }
        } catch (_: Exception) {
            statuses = entries.associate { it.path to "denied" }
            emptyList()
        }
    }

    suspend fun awaitChange(app: Context) {
        val store = DeviceDirectoryStore.get(app)
        val permissions = callbackFlow {
            val ops = app.getSystemService(AppOpsManager::class.java)
            val listener = AppOpsManager.OnOpChangedListener { _, _ -> trySend(Unit) }
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching { ops?.startWatchingMode("android:manage_external_storage", app.packageName, listener) }
            }
            trySend(Unit)
            awaitClose { runCatching { ops?.stopWatchingMode(listener) } }
        }
        combine(store.changes().catch { emit(emptyList()) }, permissions, refresh) { _, _, seq ->
            val current = runCatching { store.authorizationSnapshot() }.getOrNull()
            current != grants || seq != attempt || (current?.directories?.isNotEmpty() == true && hasAccess() != access)
        }.first { it }
    }

    companion object {
        const val PHONE_STORAGE_ROOT = "/workspace/storage"
        // 旧版 App 兼容：Dev.14 以前的会话记录了旧 cwd。旧 APK 退出使用且旧会话无引用后，
        // 与 prepare 中的别名和 deck-host-control.mjs 中的迁移一并删除。
        const val OLD_PHONE_STORAGE_ROOT = "/workspace/手机存储"
        private val refresh = MutableStateFlow(0L)
        val enabled get() = GuestBackend.selected == GuestBackend.Janux
        fun hasAccess() = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        fun retry() = refresh.update { it + 1 }
        fun snapshot(context: Context): NativeDirectoryMounts? {
            if (!enabled) return null
            val store = DeviceDirectoryStore.get(context)
            return NativeDirectoryMounts(runCatching { store.authorizationSnapshot() }.getOrNull(), hasAccess(), refresh.value)
        }

        /** Reject aliases, ambiguous CLI separators and overlapping grants with different lifetimes. */
        fun relativePaths(entries: List<AuthorizedDeviceDirectory>, user: Int): List<String> {
            require(entries.size <= 32)
            val paths = entries.map { grant ->
                val path = grant.path
                val prefix = if (path.startsWith("/sdcard/")) "/sdcard/" else "/storage/emulated/$user/"
                require(path.startsWith(prefix) && path.length <= 1024 && ':' !in path && path.none { it.isISOControl() })
                val rel = path.removePrefix(prefix)
                val parts = rel.split('/')
                require(parts.size <= 128 && parts.none { it.isEmpty() || it == "." || it == ".." })
                rel
            }
            for (i in paths.indices) for (j in 0 until i) {
                val a = paths[i] + "/"
                val b = paths[j] + "/"
                require(!a.startsWith(b, ignoreCase = true) && !b.startsWith(a, ignoreCase = true))
            }
            return paths
        }
    }
}
