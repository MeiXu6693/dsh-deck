package com.meixu6693.dshdeck.cap.phone.shell

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants.*
import android.system.StructStat
import android.util.Base64
import org.json.JSONObject
import java.io.File

/** One bounded operation under the helper's current session and directory grants. */
internal class WorkspaceFiles(
    private val policy: DeviceFilePolicy,
    private val writable: BooleanArray,
    private val user: Int,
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

    private fun list(p: String, request: JSONObject): JSONObject {
        val names = JSONObject()
        val result = JSONObject().put("names", names)
        val after = request.optString("after")
        if (after.isEmpty()) roots.mapNotNull { root ->
            root.path.takeIf { it.startsWith("$p/") }?.removePrefix("$p/")?.substringBefore('/')
        }.distinct().forEach { names.put(it, 4) }
        if (!policy.allowsDirectory(p)) {
            require(p == base || ancestor(p))
            return result
        }
        val entries = ShellFiles.list(p, after.ifEmpty { null }, 128, user, policy)
        if (entries.getString("status") != "ok") throw ErrnoException("list", EIO)
        val types = entries.getIntArray("types")!!
        entries.getStringArrayList("names")!!.forEachIndexed { i, name ->
            if (types[i] == 1 || (types[i] == 2 && policy.allowsDirectory("$p/$name"))) names.put(name, if (types[i] == 2) 4 else 8)
        }
        return result.put("next", entries.getString("next"))
    }

    private fun call(q: JSONObject): JSONObject {
        val p = path(q.getString("path"))
        val op = q.getString("op")
        if (op == "list") return list(p, q)
        if (op == "stat" && (p == base || ancestor(p) && !policy.allowsDirectory(p))) {
            return JSONObject().put("dir", true).put("write", writableDirectory(p))
        }
        require(policy.allowsFile(p) || policy.allowsDirectory(p))
        val parent = p.substringBeforeLast('/')
        if (op != "stat" && op != "read") {
            if (!writableDirectory(parent) || protected(p)) throw ErrnoException(op, EROFS)
        }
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
                    "truncate" -> Os.ftruncate(fd, offset)
                    "sync" -> Os.fsync(fd)
                }
                result
            } finally { Os.close(fd) }
        }
    }
}
