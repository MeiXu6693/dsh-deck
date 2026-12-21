package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineWorkspace
import com.meixu6693.dshdeck.core.sandbox.LocalWorkspaceBackend
import com.meixu6693.dshdeck.core.sandbox.NativeWorkspaceStoreFs
import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import java.io.File
import kotlinx.coroutines.sync.Mutex

/** One private work tree per installed store, shared by Web, SDK tasks and terminals. */
internal class SandboxWorkspace(
    private val dirs: SandboxDirs,
    runtime: AppineRuntime,
    onOverflow: ((Int) -> Unit)? = null,
) {
    val lock = Mutex()
    @Volatile private var generation: String? = null
    private var notified = 0
    private val sync by lazy {
        AppineWorkspace(
            domain = "app-work:" + dirs.root.canonicalPath,
            backend = LocalWorkspaceBackend("app-work", dirs.work, dirs.gate, writable = true, privateSnapshot = true) {
                dirs.root.isDirectory
            },
            store = dirs.rootfs,
            files = NativeWorkspaceStoreFs(runtime),
            journal = File(dirs.root, "work-journal.json"),
            onPrivateOverflow = onOverflow?.let { notify ->
                { count ->
                    if (count != notified) notify(count)
                    notified = count
                }
            },
        )
    }

    // The private installation marker changes even when the same runtime is reinstalled.
    suspend fun begin() {
        val marker = File(dirs.root, "runtime-installed.json")
        val key = if (marker.isFile) WorkspacePaths.sha256File(marker) else ""
        if (key != generation) {
            sync.open()
            generation = key
        }
        sync.beginSession()
    }

    suspend fun end(writeBack: Boolean) = sync.endSession(writeBack)

    fun revoke() {
        generation = null
        sync.revoke()
    }
}
