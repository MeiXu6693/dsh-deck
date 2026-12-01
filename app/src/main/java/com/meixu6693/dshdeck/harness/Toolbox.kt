package com.meixu6693.dshdeck.harness

import android.content.Context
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
    private const val ASSET = "toolbox/python3.14.zip"
    private const val MARKER = ".deck-toolbox-1"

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

    /** Environment entries for any process that should see bash/python3 on PATH. */
    fun environment(context: Context): Map<String, String> {
        if (!installed(context)) return emptyMap()
        val root = root(context)
        return mapOf(
            "PATH" to File(root, "bin").path + ":/system/bin:/system/xbin",
            "PYTHONHOME" to File(root, "usr").path,
            "PYTHONNOUSERSITE" to "1",
        )
    }
}
