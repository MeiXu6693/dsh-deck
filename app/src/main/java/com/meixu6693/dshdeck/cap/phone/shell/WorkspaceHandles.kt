package com.meixu6693.dshdeck.cap.phone.shell

import android.system.ErrnoException
import android.system.OsConstants.EMFILE
import java.io.FileDescriptor

/**
 * Open files kept by the helper for the current file policy session.
 * Bounded, closed on release and cleared whenever the policy or session changes.
 * Access is serialized by ShellService.filePolicyLock.
 */
internal class WorkspaceHandles {
    internal class Handle(
        val fd: FileDescriptor,
        val readable: Boolean,
        val writable: Boolean,
        val grants: BooleanArray,
    )

    private val handles = HashMap<Long, Handle>()
    private var next = 1L

    fun open(fd: FileDescriptor, readable: Boolean, writable: Boolean, grants: BooleanArray): Long {
        if (handles.size >= MAX) throw ErrnoException("open", EMFILE)
        val id = next++
        handles[id] = Handle(fd, readable, writable, grants.copyOf())
        return id
    }

    fun get(id: Long): Handle? = handles[id]

    fun close(id: Long) {
        handles.remove(id)?.let { runCatching { android.system.Os.close(it.fd) } }
    }

    fun clear() {
        handles.values.forEach { runCatching { android.system.Os.close(it.fd) } }
        handles.clear()
    }

    internal companion object {
        private const val MAX = 1024
        const val READ = 1
        const val WRITE = 2
    }
}
