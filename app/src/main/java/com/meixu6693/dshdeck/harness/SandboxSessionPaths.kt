package com.meixu6693.dshdeck.harness

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The persisted session selects the boundary. Neither the launcher nor the caller may widen it. */
internal data class SandboxSessionPaths(val root: File, val cwd: File, val mount: String, val chdir: String) {
    companion object {
        fun resolve(
            work: File,
            single: File?,
            sessionCwd: String,
            requestedRoot: String?,
            requestedCwd: String,
            direct: Boolean,
        ): SandboxSessionPaths {
            val base = work.canonicalFile
            val anchor = single?.canonicalFile ?: base
            fun reject(field: String, value: String, reason: String): Nothing {
                val display = value.take(512).map { if (it.isISOControl()) '?' else it }.joinToString("")
                throw IllegalArgumentException(
                    "Deck sandbox [$field] '$display' $reason. Open an existing session folder under $anchor and use a workdir inside it.",
                )
            }
            fun resolveDirectory(value: String, field: String): File {
                if (!value.startsWith('/') || value.length > 4096 || value.any(Char::isISOControl) ||
                    value.drop(1).split('/').any { it.isEmpty() || it == "." || it == ".." }
                ) reject(field, value, "is not a valid absolute directory")
                val path = when {
                    value == "/workspace" -> anchor
                    value.startsWith("/workspace/") -> File(anchor, value.removePrefix("/workspace/"))
                    direct -> File(value)
                    else -> reject(field, value, "is outside /workspace")
                }
                // /data/user/0 and /data/data can be aliases. Only canonicalize the host prefix.
                // Reject symlinks below work including a link to another valid project.
                val prefix = listOf(work.absoluteFile, base).firstOrNull { path.startsWith(it) }
                    ?: reject(field, value, "is outside $base")
                val real = base.resolve(path.relativeTo(prefix))
                if (real == base || !real.startsWith(anchor)) reject(field, value, "is not a session workspace")
                if (!Files.isDirectory(real.toPath(), LinkOption.NOFOLLOW_LINKS) || real.canonicalFile != real) {
                    reject(field, value, "is missing or crosses a symbolic link")
                }
                return real
            }
            val root = resolveDirectory(sessionCwd, "session.cwd")
            if (requestedRoot != null && resolveDirectory(requestedRoot, "policy.workspaceRoot") != root) {
                reject("policy.workspaceRoot", requestedRoot, "does not match session.cwd '$root'")
            }
            val cwd = resolveDirectory(requestedCwd, "workdir")
            if (!cwd.startsWith(root)) reject("workdir", requestedCwd, "is outside session.cwd '$root'")
            val mount = if (direct) root.path else sessionCwd
            return SandboxSessionPaths(root, cwd, mount, if (direct) cwd.path else requestedCwd)
        }
    }
}
