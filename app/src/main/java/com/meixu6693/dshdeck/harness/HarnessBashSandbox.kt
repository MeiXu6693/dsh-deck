package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import java.io.Closeable
import java.io.File

/**
 * Compatibility surface for the old Android socket Bash backend.
 *
 * With Appine, DSH and every shell run inside the same guest store and share the same
 * Linux runtime; the separate host-side launcher/socket is no longer started. The state
 * reports the real guest availability instead of pretending a socket is listening.
 */
internal class HarnessBashSandbox(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    @Suppress("unused") private val sessionCwd: suspend (String) -> String?,
    @Suppress("unused") private val socketFile: File,
    @Suppress("unused") private val singleWorkspace: File?,
    @Suppress("unused") private val sandboxKey: String,
) : Closeable {
    data class Status(val ready: Boolean, val detail: String, val listening: Boolean)

    @Volatile private var started = false

    fun start() {
        started = true
    }

    override fun close() {
        started = false
    }

    fun status(): Status {
        val ready = started && sandbox.status() is SandboxStatus.Ready
        return Status(
            ready = ready,
            detail = if (ready) "Appine guest runtime (shared store; upstream subprocess inside guest)"
            else "Appine guest runtime is not ready",
            listening = false,
        )
    }
}
