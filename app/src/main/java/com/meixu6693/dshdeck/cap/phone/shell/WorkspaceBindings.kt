package com.meixu6693.dshdeck.cap.phone.shell

/**
 * FUSE can outlive a helper process. Each new helper can start numbering its own
 * descriptors at one, so never expose those numbers to FUSE. Held under deviceFilesLock.
 */
internal class WorkspaceBindings {
    private var session: String? = null
    private var revision = -1L
    private var next = 1L
    private val handles = mutableMapOf<Long, Long>()

    fun bind(session: String, revision: Long) {
        if (this.session == session && this.revision == revision) return
        handles.clear()
        this.session = session
        this.revision = revision
    }

    fun open(remote: Long): Long {
        check(session != null && remote > 0 && next > 0)
        val local = next++
        handles[local] = remote
        return local
    }

    operator fun get(local: Long): Long? = handles[local]

    fun release(local: Long) {
        handles.remove(local)
    }
}
