package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.ProcRunner
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipInputStream

/**
 * GNU bash and CPython, packaged for bionic (Termux) and shipped with the APK.
 *
 * Android only lets an app execve() files in apk_data_file, so the two executables
 * live in nativeLibraryDir as libdeckbash.so / libdeckpython.so. This helper gives
 * them ordinary command names through symlinks in files/sandbox/toolbox/bin (exec
 * through a symlink resolves to the allowed nativeLibraryDir inode), and extracts
 * the CPython standard library next to them.
 *
 * Layout on device:
 *   files/sandbox/toolbox/bin/{bash,node,python3,python3.14,python,rg}  -> nativeLibraryDir
 *   files/sandbox/toolbox/usr/lib/python3.14/...                   (from the asset zip)
 */
internal object Toolbox {
    private val commandName = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]*")
    private const val ASSET = "toolbox/python3.14.zip"
    private const val MARKER = ".deck-toolbox-1"
    /** Guest binaries the DSH host spawns itself: forge runs gh/glab, the Git panel runs git. */
    private val hostTools = listOf("gh", "glab", "git")

    fun root(context: Context): File = File(context.filesDir, "sandbox/toolbox")

    private fun usr(context: Context): File = File(root(context), "usr")

    fun installed(context: Context): Boolean = File(root(context), MARKER).isFile

    /** Idempotent; safe to call on every host start. */
    fun ensure(context: Context) {
        val root = root(context)
        val usr = usr(context)
        val native = File(context.applicationInfo.nativeLibraryDir)
        if (!installed(context)) {
            usr.mkdirs()
            extractAssetZip(context, ASSET, usr)
            File(root, MARKER).writeText(File(usr, "lib/python3.14/os.py").takeIf(File::isFile)?.length()?.toString() ?: "empty")
        }
        val bin = File(root, "bin").apply { mkdirs() }
        link(File(native, "libdeckbash.so"), File(bin, "bash"))
        link(File(native, "libnodebionic.so"), File(bin, "node"))
        for (name in listOf("python3", "python3.14", "python")) link(File(native, "libdeckpython.so"), File(bin, name))
        link(File(native, "libdeckrg.so"), File(bin, "rg"))
    }

    /** The config belongs to one host. Its launchers and targets share that host's lifetime. */
    fun registerCommands(dirs: SandboxDirs, config: File) {
        val launcher = dirs.lib("libdecktoolcli.so")
        if (!launcher.isFile) return
        val packages = listOf(File(dirs.rootfs, "usr/lib/node_modules/npm"), File(config, "pnpm"))
        val bin = File(config, "bin").apply { mkdirs() }
        val entries = File(config, "cli").apply { mkdirs() }
        for (pkg in packages) {
            val manifest = File(pkg, "package.json")
            if (!manifest.isFile) continue
            val commands = JSONObject(manifest.readText()).getJSONObject("bin")
            for (name in commands.keys()) {
                require(commandName.matches(name)) { "Invalid packaged command name: $name" }
                val script = File(pkg, commands.getString(name)).canonicalFile
                require(script.startsWith(pkg.canonicalFile) && script.isFile) { "Missing packaged command: $name" }
                link(script, File(entries, name))
                link(launcher, File(bin, name))
            }
        }
        // Android cannot execve an Alpine ELF in app data, so the host-spawned
        // gh/glab aliases go through the launcher: deck-alpine-tools.sh re-enters
        // the same abwrap view the agent's bash uses. Only these two commands join
        // the host PATH; agent shells and terminals keep their own Alpine view.
        val alpineBin = File(config, "alpine-bin").apply { mkdirs() }
        for (name in hostTools) {
            if (File(dirs.rootfs, "usr/bin/$name").isFile) link(launcher, File(alpineBin, name))
        }
    }

    fun extractAssetZip(context: Context, asset: String, directory: File) {
        val root = directory.canonicalFile
        root.mkdirs()
        context.assets.open(asset).use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val target = File(root, entry.name).canonicalFile
                    require(target.path.startsWith(root.path + File.separator)) {
                        "Asset entry escapes the install root: " + entry.name
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered().use { output -> zip.copyTo(output) }
                    }
                    zip.closeEntry()
                }
            }
        }
    }

    private fun link(target: File, link: File) {
        if (!target.isFile) return
        val current = runCatching { Files.readSymbolicLink(link.toPath()) }.getOrNull()
        if (current?.toString() == target.path) return
        Files.deleteIfExists(link.toPath())
        Files.createSymbolicLink(link.toPath(), target.toPath())
    }

    /** The trusted Node host only. Bash and terminals have their own Alpine environment. */
    fun environment(
        dirs: SandboxDirs,
        config: File,
        workspace: File? = null,
        network: Boolean = false,
        dns: List<String> = emptyList(),
    ): Map<String, String> = buildMap {
        val root = File(dirs.root, "toolbox")
        val nativeBin = File(root, "bin")
        val cliBin = File(config, "bin")
        val path = listOf(nativeBin, cliBin).filter(File::isDirectory).map(File::getCanonicalPath)
        val alpineBin = File(config, "alpine-bin")
        val search = path + listOf("/system/bin", "/system/xbin")
        if (workspace != null && alpineBin.isDirectory) {
            put("PATH", (search + alpineBin.canonicalPath).joinToString(":"))
            put("DECK_ALPINE_WORKSPACE", workspace.canonicalPath)
            put("DECK_ALPINE_ROOTFS", dirs.rootfs.canonicalPath)
            put("DECK_ALPINE_NATIVE", dirs.nativeDir.canonicalPath)
            put("DECK_ALPINE_NETWORK", if (network) "on" else "off")
            put("DECK_ALPINE_DNS", dns.joinToString(" "))
            put("DECK_ALPINE_TZ", ProcRunner.timezone())
            put("DECK_ALPINE_STATE", File(config, "alpine-state").apply { mkdirs() }.canonicalPath)
            // The same credential directory the terminal and agent bash mount.
            put("DECK_ALPINE_GH_DIR", dirs.gh.apply { mkdirs() }.canonicalPath)
        } else put("PATH", search.joinToString(":"))
        if (File(root, "usr/lib/python3.14/os.py").isFile) put("PYTHONHOME", File(root, "usr").canonicalPath)
        val bash = File(nativeBin, "bash")
        if (bash.canExecute()) {
            put("SHELL", bash.absolutePath)
            put("npm_config_script_shell", bash.absolutePath)
        }
        val certificates = File(config, "ca-certificates.pem")
        if (certificates.isFile) put("NODE_EXTRA_CA_CERTS", certificates.canonicalPath)
    }
}
