package com.meixu6693.dshdeck.cap.phone.shell

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Serialized by ShellService.filePolicyLock. Only complete, unchanged listings are reusable. */
internal class WorkspaceDirectories(private val now: () -> Long) {
    interface Source : AutoCloseable {
        val path: String
        /** Revalidate the pinned directory and return its identity and mtime. */
        fun stamp(): String
        fun entries(): Iterator<Pair<String, Int>>
    }

    private class Listing(val stamp: String, var cost: Int) {
        val pages = ArrayList<ByteArray>()
        var completed: Long? = null
        var readers = 0
    }

    private class Cursor(val source: Source) {
        var offset = 0L
        var stream: Iterator<Pair<String, Int>>? = null
        var pending: Pair<ByteArray, Int>? = null
        var building: Listing? = null
        var cached: Listing? = null
        var page = 0
        var pos = 0
        var done = false
    }

    private val handles = mutableMapOf<String, Cursor>()
    private val lru = LinkedHashMap<String, Listing>(16, .75f, true)
    private var used = 0

    fun open(source: Source): String {
        try {
            check(handles.size < 128)
            val id = UUID.randomUUID().toString()
            source.stamp()
            handles[id] = Cursor(source)
            return id
        } catch (e: Throwable) {
            source.close()
            throw e
        }
    }

    private fun drop(path: String) {
        val old = lru.remove(path) ?: return
        if (old.readers == 0) used -= old.cost
        for (cursor in handles.values) if (cursor.building === old) cursor.building = null
    }

    fun invalidate(path: String) {
        val parent = path.substringBeforeLast('/')
        for (key in lru.keys.toList()) {
            if (key == parent || key == path || key.startsWith("$path/")) drop(key)
        }
    }

    private fun release(c: Cursor) {
        if (c.building != null) drop(c.source.path)
        c.cached?.let {
            if (--it.readers == 0 && !lru.containsValue(it)) used -= it.cost
        }
        c.cached = null
        c.building = null
    }

    fun close(id: String) {
        val c = handles.remove(id) ?: return
        release(c)
        runCatching { c.source.close() }
    }

    fun clear() {
        handles.keys.toList().forEach(::close)
        lru.clear()
        used = 0
    }

    // Builders share the same budget as completed listings and pinned readers.
    private fun reserve(path: String, bytes: Int): Boolean {
        while (used + bytes > 8 * 1024 * 1024) {
            val victim = lru.entries.firstOrNull { it.key != path && it.value.readers == 0 }
                ?: return false
            drop(victim.key)
        }
        used += bytes
        return true
    }

    private fun start(c: Cursor, stamp: String) {
        val path = c.source.path
        val hit = lru[path]
        if (hit != null && hit.completed != null) {
            if (hit.stamp == stamp && now() - hit.completed!! in 0L until 3000L) {
                hit.readers++
                c.cached = hit
                return
            }
            drop(path)
        }
        val cost = 256 + 2 * path.length
        if (!lru.containsKey(path) && reserve(path, cost)) {
            c.building = Listing(stamp, cost).also { lru[path] = it }
        }
        c.stream = c.source.entries()
    }

    /** Linux fuse_dirent, little endian. One bounded reply, no guest-side read ahead. */
    fun read(id: String, path: String, offset: Long, size: Int): ByteArray? {
        val c = handles[id] ?: return null
        if (c.source.path != path) return null
        require(size in 1..65536 && offset >= 0)
        try {
            val stamp = c.source.stamp()
            if (c.offset != offset) {
                // seekdir/rewinddir can revisit cookies even after a short getdents.
                release(c)
                c.stream = null
                c.pending = null
                c.offset = 0
                c.page = 0
                c.pos = 0
                c.done = false
            }
            if (c.done) return ByteArray(0)
            if (c.stream == null && c.cached == null) start(c, stamp)
            if (c.offset < offset && c.building != null) drop(path)
            val out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            val cached = c.cached
            if (cached != null) {
                while (c.page < cached.pages.size) {
                    val bytes = cached.pages[c.page]
                    val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    while (c.pos < bytes.size) {
                        val length = (31 + input.getInt(c.pos + 16)) and -8
                        if (c.offset >= offset) {
                            if (length > out.remaining()) return out.array().copyOf(out.position())
                            out.put(bytes, c.pos, length)
                        }
                        c.offset++
                        c.pos += length
                    }
                    c.page++
                    c.pos = 0
                }
                c.done = true
                return out.array().copyOf(out.position())
            }
            val stream = checkNotNull(c.stream)
            while (true) {
                if (c.pending == null) {
                    if (!stream.hasNext()) {
                        c.done = true
                        break
                    }
                    val (name, type) = stream.next()
                    c.pending = name.toByteArray() to type
                }
                val (name, type) = checkNotNull(c.pending)
                val length = (31 + name.size) and -8
                if (c.offset >= offset) {
                    if (length > out.remaining()) break
                    val end = out.position() + length
                    out.putLong(-1L).putLong(c.offset + 1).putInt(name.size).putInt(type).put(name)
                    out.position(end)
                }
                c.offset++
                c.pending = null
            }
            val bytes = out.array().copyOf(out.position())
            c.building?.let { listing ->
                val cost = bytes.size + 48
                if (listing.stamp != stamp ||
                    (c.done && c.source.stamp() != stamp) || !reserve(path, cost)) {
                    drop(path)
                } else {
                    listing.cost += cost
                    listing.pages.add(bytes)
                    if (c.done) {
                        listing.completed = now()
                        c.building = null
                    }
                }
            }
            return bytes
        } catch (e: Throwable) {
            close(id)
            throw e
        }
    }
}
