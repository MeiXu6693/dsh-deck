package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.cap.sandbox.ShareRules
import java.io.File

/** One invocation owns its grant. No mutable session-wide list of writable roots. */
internal sealed interface SandboxGrant {
    data object None : SandboxGrant
    data class Directory(val root: File) : SandboxGrant
    data class Download(val name: String) : SandboxGrant
    data class Install(val packages: List<String>) : SandboxGrant

    companion object {
        const val DOWNLOAD = "/sdcard/Download/"
        const val INSTALL = "/usr/bin/apt-get"
        private val add = Regex("""(?:/usr/bin/)?apt-get[ \t]+install[ \t]+([a-z0-9+.-]+(?:[ \t]+[a-z0-9+.-]+)*)""")
        private val PACKAGE = Regex("""[a-z0-9][a-z0-9+.-]{0,95}""")

        fun resolve(work: File, mode: String, target: String?, command: String?, pty: Boolean): SandboxGrant {
            val packages = command?.trim()?.let(add::matchEntire)?.groupValues?.get(1)
            if (mode != "danger-full-access") {
                require(target == null) { "Deck sandbox [approval] '$target' needs one-shot approval and justification." }
                require(packages == null) { "Deck sandbox [apt] '$INSTALL' needs sandbox_permissions danger-full-access and a justification." }
                return None
            }
            require(!pty) { "Deck sandbox [terminal] a persistent terminal cannot use one-shot permissions." }
            require(!target.isNullOrBlank()) { "Deck sandbox [approval] specify one target for this operation." }
            if (target == INSTALL) {
                val names = packages?.split(Regex("""[ \t]+"""))
                require(!names.isNullOrEmpty() && names.size <= 32 && names.all(PACKAGE::matches)) {
                    "Deck sandbox [apt] use only 'apt-get install package …' with signed Debian repository packages."
                }
                return Install(names)
            }
            if (target.startsWith(DOWNLOAD)) {
                val name = target.removePrefix(DOWNLOAD)
                require(ShareRules.plainName(name) && name == ShareRules.fitName(name) && name == name.trim()) {
                    "Deck sandbox [Downloads] '$target' must be a single file under $DOWNLOAD."
                }
                return Download(name)
            }
            require(command != null) { "Deck sandbox [Downloads] only a file under $DOWNLOAD can be exported." }
            val dir = SandboxSessionPaths.resolve(work, null, target, target, target, direct = true).root
            require(dir.path == target) { "Deck sandbox [approval] use the real directory path '$dir'." }
            return Directory(dir)
        }
    }
}
