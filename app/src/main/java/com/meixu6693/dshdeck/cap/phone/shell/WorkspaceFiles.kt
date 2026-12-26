package com.meixu6693.dshdeck.cap.phone.shell

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import android.system.StructStat
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** One bounded operation under the helper's current session and directory grants. */
internal class WorkspaceFiles(
    private val policy: DeviceFilePolicy,
    private val writable: BooleanArray,
    private val user: Int,
    private val directories: WorkspaceDirectories,
    private val handles: WorkspaceHandles,
) {
    private val base = "/storage/emulated/$user"
    private val roots = policy.roots

    fun execute(raw: String): String = try {
        call(JSONObject(raw)).toString()
    } catch (e: ErrnoException) {
        JSONObject().put("error", e.errno).toString()
    } catch (_: Exception) {
        JSONObject().put("error", EACCES).toString()
    }

    private fun path(rel: String): String {
        require(rel.length <= 4096 && rel.startsWith('/') && '\u0000' !in rel)
        if (rel == "/") return base
        require(rel.drop(1).split('/').none { it.isEmpty() || it == "." || it == ".." })
        return base + rel
    }

    private fun ancestor(p: String) = roots.any { it.path.startsWith("$p/") }
    private fun protected(p: String) = p == base || ancestor(p) || roots.any { it.path == p }

    // A narrower read-only grant wins over an enclosing writable grant.
    private fun writableDirectory(p: String): Boolean {
        val i = roots.indices.filter { p == roots[it].path || p.startsWith(roots[it].path + "/") }
            .maxByOrNull { roots[it].path.length } ?: return false
        return roots.indices.filter { roots[it].path == roots[i].path }
            .all { writable[it] && (p == roots[it].path || roots[it].recursive) }
    }

    /** Pin the parent while acting on a single basename. Never open through a final symlink. */
    private fun <T> inParent(p: String, block: (String) -> T): T {
        require(p != base)
        val parent = p.substringBeforeLast('/')
        val fd = Os.open(parent, O_NONBLOCK or O_RDONLY or O_NOFOLLOW or O_CLOEXEC, 0)
        try {
            return ParcelFileDescriptor.dup(fd).use {
                val held = "/proc/self/fd/${it.fd}"
                require(S_ISDIR(Os.fstat(fd).st_mode))
                require(File(held).canonicalPath == parent)
                block("$held/${p.substringAfterLast('/')}")
            }
        } finally { Os.close(fd) }
    }

    private fun attr(p: String, st: StructStat): JSONObject {
        val dir = S_ISDIR(st.st_mode)
        require(if (dir) policy.allowsDirectory(p) else S_ISREG(st.st_mode) && policy.allowsFile(p))
        return JSONObject().put("dir", dir).put("ino", st.st_ino.toString())
            .put("size", st.st_size).put("time", st.st_mtime)
            .put("write", writableDirectory(if (dir) p else p.substringBeforeLast('/')))
    }

    /** Open or create one regular file and retain its descriptor for this policy session. */
    private fun open(q: JSONObject): JSONObject {
        val p = path(q.getString("path"))
        val create = q.optBoolean("create", false)
        val flags = q.optInt("flags", 0)
        val access = flags and O_ACCMODE
        require(p != base)
        require(policy.allowsFile(p))
        val parent = p.substringBeforeLast('/')
        if (create || access != O_RDONLY) {
            if (!writableDirectory(parent) || protected(p)) throw ErrnoException("open", EROFS)
        }
        if (create) directories.invalidate(p)
        return inParent(p) { name ->
            val openFlags = (if (create) access or O_CREAT or O_EXCL else access) or
                O_NOFOLLOW or O_NONBLOCK or O_CLOEXEC
            val fd = Os.open(name, openFlags, 384)
            try {
                val st = Os.fstat(fd)
                require(S_ISREG(st.st_mode))
                val meta = attr(p, st)
                if (!create && q.optString("ino", "").isNotEmpty() && q.getString("ino") != meta.getString("ino")) {
                    throw ErrnoException("open", ESTALE)
                }
                meta.put("handle", handles.open(fd, access == O_RDONLY || access == O_RDWR,
                    access == O_WRONLY || access == O_RDWR, writable))
            } catch (e: Throwable) {
                Os.close(fd)
                throw e
            }
        }
    }

    /** Read one bounded chunk from an open session handle. */
    fun readHandle(handle: Long, offset: Long, size: Int): ByteArray {
        if (offset < 0 || size !in 0..65536) throw ErrnoException("read", EINVAL)
        val h = handles.get(handle) ?: throw ErrnoException("read", EBADF)
        if (!h.readable) throw ErrnoException("read", EBADF)
        val data = ByteArray(size)
        val count = Os.pread(h.fd, data, 0, size, offset)
        return if (count == size) data else data.copyOf(count)
    }

    /** Write one bounded chunk to an open session handle. */
    fun writeHandle(handle: Long, offset: Long, data: ByteArray): Int {
        if (offset < 0 || data.size > 65536) throw ErrnoException("write", EINVAL)
        val h = handles.get(handle) ?: throw ErrnoException("write", EBADF)
        if (!h.writable) throw ErrnoException("write", EBADF)
        if (!h.grants.contentEquals(writable)) throw ErrnoException("write", EACCES)
        return Os.pwrite(h.fd, data, 0, data.size, offset)
    }

    private inner class Directory(override val path: String, private val expected: String?) : WorkspaceDirectories.Source {
        // A virtual ancestor lists at most the next components of 32 grants.
        // Never open shared storage just to show the mount picker.
        private val virtual = roots.mapNotNull { root ->
            root.path.takeIf { it.startsWith("$path/") }?.removePrefix("$path/")?.substringBefore('/')
        }.toSet()
        private val pinned = if (policy.allowsDirectory(path)) {
            val fd = Os.open(path, O_RDONLY or O_NONBLOCK or O_NOFOLLOW or O_CLOEXEC, 0)
            try { ParcelFileDescriptor.dup(fd) } finally { Os.close(fd) }
        } else null
        private var stream: DirectoryStream<Path>? = null

        override fun stamp(): String {
            val dir = pinned ?: run {
                if (expected != null) throw ErrnoException("directory", ESTALE)
                return "virtual"
            }
            require(File("/proc/self/fd/${dir.fd}").canonicalPath == path)
            val st = Os.fstat(dir.fileDescriptor)
            val current = Os.lstat(path)
            if (!S_ISDIR(st.st_mode) || (expected != null && st.st_ino.toString() != expected) ||
                st.st_dev != current.st_dev || st.st_ino != current.st_ino) {
                throw ErrnoException("directory", ESTALE)
            }
            return "${st.st_dev}:${st.st_ino}:${st.st_mtim.tv_sec}:${st.st_mtim.tv_nsec}"
        }

        override fun entries(): Iterator<Pair<String, Int>> {
            stream?.close()
            return iterator {
                for (name in virtual) yield(name to 4)
                val dir = pinned ?: return@iterator
                val opened = Files.newDirectoryStream(Paths.get("/proc/self/fd/${dir.fd}"))
                stream = opened
                // The pinned parent is itself authorized. Immediate regular files
                // always belong to it, and a recursive grant covers every subdir.
                val recursive = policy.allowsDescendants(path)
                for (entry in opened) {
                    val name = entry.fileName.toString()
                    if (name in virtual) continue
                    val mode = try { Os.lstat(entry.toString()).st_mode } catch (e: ErrnoException) {
                        if (e.errno == ENOENT) continue else throw e
                    }
                    when {
                        S_ISREG(mode) -> yield(name to 8)
                        S_ISDIR(mode) && (recursive || policy.allowsDirectory("$path/$name")) -> yield(name to 4)
                    }
                }
                opened.close()
                stream = null
            }
        }

        override fun close() {
            try { stream?.close() } finally { pinned?.close() }
        }
    }

    private fun call(q: JSONObject): JSONObject {
        val op = q.getString("op")
        if (op == "capabilities") return JSONObject().put("io", 1)
        if (op == "release") {
            q.optLong("handle", 0).takeIf { it != 0L }?.let { handles.close(it) }
            return JSONObject()
        }
        if (op == "open") return open(q)
        if (op == "sync" && q.has("handle")) {
            val h = handles.get(q.getLong("handle")) ?: throw ErrnoException(op, EBADF)
            if (!h.grants.contentEquals(writable)) throw ErrnoException(op, EACCES)
            Os.fsync(h.fd)
            return JSONObject()
        }
        val p = path(q.getString("path"))
        when (op) {
            "resetdirs" -> { directories.clear(); handles.clear(); return JSONObject() }
            "closedir" -> { directories.close(q.getString("handle")); return JSONObject() }
            "opendir", "readdir" -> {
                require(p == base || ancestor(p) || policy.allowsDirectory(p))
                if (op == "opendir") {
                    val expected = if (q.has("ino")) q.getString("ino") else null
                    return JSONObject().put("handle", directories.open(Directory(p, expected)))
                }
                val data = directories.read(q.getString("handle"), p, q.getLong("offset"), q.getInt("size"))
                    ?: throw ErrnoException(op, ESTALE)
                return JSONObject().put("data", Base64.encodeToString(data, Base64.NO_WRAP))
            }
        }
        if (op == "stat" && (p == base || ancestor(p) && !policy.allowsDirectory(p))) {
            return JSONObject().put("dir", true).put("write", writableDirectory(p))
        }
        require(policy.allowsFile(p) || policy.allowsDirectory(p))
        val parent = p.substringBeforeLast('/')
        if (op != "stat" && op != "read") {
            if (!writableDirectory(parent) || protected(p)) throw ErrnoException(op, EROFS)
        }
        // Invalidate before the syscall so partial writes and failed post-write stats are covered.
        if (op != "stat" && op != "read" && op != "sync") directories.invalidate(p)
        return inParent(p) { name ->
            val result = JSONObject()
            if (op == "mkdir") {
                require(policy.allowsDirectory(p))
                Os.mkdir(name, 448)
                return@inParent attr(p, Os.lstat(name))
            }
            if (op != "create") {
                val st = Os.lstat(name)
                val meta = attr(p, st)
                if (op == "stat") return@inParent meta
                if (q.optString("ino") != meta.getString("ino")) throw ErrnoException(op, ESTALE)
                when (op) {
                    "unlink" -> { require(S_ISREG(st.st_mode)); Os.remove(name); return@inParent result }
                    "rmdir" -> { require(S_ISDIR(st.st_mode)); Os.remove(name); return@inParent result }
                    "rename" -> {
                        val to = path(q.getString("to"))
                        require(!protected(to) && writableDirectory(to.substringBeforeLast('/')))
                        require(if (S_ISDIR(st.st_mode)) policy.allowsDirectory(to) else policy.allowsFile(to))
                        directories.invalidate(to)
                        inParent(to) { dest -> Os.rename(name, dest) }
                        return@inParent result
                    }
                }
                require(S_ISREG(st.st_mode))
            }
            val flags = when (op) {
                "create" -> O_CREAT or O_EXCL or O_WRONLY
                "read" -> O_RDONLY
                "write", "truncate", "sync" -> O_WRONLY
                else -> throw ErrnoException(op, ENOSYS)
            }
            val fd = Os.open(name, flags or O_NOFOLLOW or O_NONBLOCK or O_CLOEXEC, 384)
            try {
                val stat = Os.fstat(fd)
                require(S_ISREG(stat.st_mode))
                if (op == "create") return@inParent attr(p, stat)
                if (q.getString("ino") != stat.st_ino.toString()) throw ErrnoException(op, ESTALE)
                val offset = q.optLong("offset")
                require(offset >= 0)
                when (op) {
                    "read" -> {
                        val data = ByteArray(q.getInt("size").also { require(it in 0..65536) })
                        val count = Os.pread(fd, data, 0, data.size, offset)
                        result.put("data", Base64.encodeToString(data, 0, count, Base64.NO_WRAP))
                    }
                    "write" -> {
                        val data = Base64.decode(q.getString("data"), Base64.DEFAULT)
                        require(data.size <= 65536)
                        result.put("count", Os.pwrite(fd, data, 0, data.size, offset))
                    }
                    "truncate" -> {
                        Os.ftruncate(fd, offset)
                        return@inParent attr(p, Os.fstat(fd))
                    }
                    "sync" -> Os.fsync(fd)
                }
                result
            } finally { Os.close(fd) }
        }
    }
}
