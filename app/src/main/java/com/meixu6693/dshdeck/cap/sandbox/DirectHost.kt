package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.harness.Toolbox
import java.io.File

/** Trusted Node host. All agent shells use AlpineRunner through the sandbox socket. */
object DirectHost {
    /** ARM64 uses the APK's Termux Node. The marker remains available for local musl probes. */
    fun enabled(context: Context): Boolean = enabled(SandboxDirs(context))

    fun enabled(dirs: SandboxDirs): Boolean = hasBionicNode(dirs) || File(dirs.root, "direct-host").isFile

    fun hasBionicNode(dirs: SandboxDirs): Boolean = File(dirs.nativeDir, "libnodebionic.so").isFile

    /** rootfs 里的 musl 运行时(loader 不用它,node 的 libgcc_s/libstdc++ 从这里加载)。 */
    fun muslDir(dirs: SandboxDirs): File {
        val dir = File(dirs.root, "musl")
        dir.mkdirs()
        val sources = listOf(
            File(dirs.rootfs, "lib/ld-musl-aarch64.so.1") to "ld-musl-aarch64.so.1",
            File(dirs.rootfs, "usr/lib/libgcc_s.so.1") to "libgcc_s.so.1",
            File(dirs.rootfs, "usr/lib/libstdc++.so.6") to "libstdc++.so.6",
        )
        for ((src, name) in sources) {
            val out = File(dir, name)
            if (!out.isFile || out.length() != src.length()) src.copyTo(out, overwrite = true)
            out.setExecutable(true, false)
        }
        return dir
    }

    /** Translate only launcher path arguments, never shell text, tokens or persisted data. */
    internal fun argument(value: String, runtime: File, config: File): String {
        val option = when {
            value.startsWith("--prefix=") -> "--prefix="
            value.startsWith("--cache=") -> "--cache="
            else -> ""
        }
        val path = value.removePrefix(option)
        for ((base, target) in listOf("/opt/deck-harness" to runtime, "/opt/deck-config" to config)) {
            if (path == base || path.startsWith("$base/")) {
                return option + target.canonicalPath + path.removePrefix(base)
            }
        }
        return value
    }

    /** 启动命令:musl loader 直接加载 node,arg0 之后按真实路径改写。 */
    fun command(
        dirs: SandboxDirs,
        runtime: File,
        config: File,
        argv: List<String>,
    ): List<String> = buildList {
        val bionic = File(dirs.nativeDir, "libnodebionic.so")
        if (bionic.isFile) {
            // bionic 版 node:直接 exec,不经过 musl loader(App 进程的 seccomp 不认 musl)。
            add(bionic.path)
            if (File(dirs.root, "direct-probe").isFile) {
                add("-e"); add("console.error('bionic-ok')")
            } else {
                argv.drop(1).forEach { add(argument(it, runtime, config)) }
            }
        } else {
            add(File(dirs.nativeDir, "libdeckmusl.so").path)
            add(File(runtime, "bin/node").takeIf(File::isFile)?.path ?: File(dirs.rootfs, "usr/bin/node").path)
            if (File(dirs.root, "direct-probe").isFile) {
                add("-e"); add("console.error('probe-ok')")
            } else {
                argv.drop(1).forEach { add(argument(it, runtime, config)) }
            }
        }
    }

    /** 把宿主 stderr 同时写进 [log] 和返回的流。 */
    fun teeStderr(process: Process, log: File): java.io.InputStream {
        val pipeOut = java.io.PipedOutputStream()
        val pipeIn = java.io.PipedInputStream(pipeOut, 64 * 1024)
        Thread({
            runCatching {
                log.parentFile?.mkdirs()
                process.errorStream.use { input ->
                    log.outputStream().buffered().use { sink ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            sink.write(buf, 0, n)
                            sink.flush()
                            runCatching { pipeOut.write(buf, 0, n); pipeOut.flush() }
                        }
                    }
                }
            }
            runCatching { pipeOut.close() }
        }, "deck-host-stderr-tee").apply { isDaemon = true; start() }
        return pipeIn
    }

    fun environment(
        dirs: SandboxDirs,
        runtime: File,
        config: File,
        home: File?,
        workspace: File,
        extra: Map<String, String>,
        network: Boolean,
        dns: List<String> = emptyList(),
    ): Map<String, String> = buildMap {
        putAll(extra)
        for (key in listOf("NODE_EXTRA_CA_CERTS", "SSL_CERT_FILE", "DECK_PNPM_CLI")) {
            extra[key]?.let { put(key, argument(it, runtime, config)) }
        }
        put("DECK_HARNESS_RUNTIME", runtime.canonicalPath)
        put("DECK_WORK_ROOT", workspace.canonicalPath)
        home?.let { put("DECK_ATTACHMENT_HOME", it.canonicalPath) }
        put("HOME", workspace.canonicalPath)
        put("DSH_HOME", home?.canonicalPath ?: File(workspace, ".dsh").canonicalPath)
        put("DECK_ANDROID_SANDBOX_SOCKET", File(config, "sandbox.sock").canonicalPath)
        val bionic = hasBionicNode(dirs)
        // bionic 版 node 的依赖库随 APK 放在 nativeLibraryDir(按原名),直接搜那里。
        put("LD_LIBRARY_PATH", if (bionic) dirs.nativeDir.path else muslDir(dirs).path)
        // 直跑没有 namespace:/tmp 不存在,DSH 的 spill 用 mkdtemp 会报 ENOENT。
        val tmp = File(dirs.root, "tmp").also { it.mkdirs() }
        put("TMPDIR", tmp.canonicalPath)
        put("TMP", tmp.canonicalPath)
        put("TEMP", tmp.canonicalPath)
        put("LANG", "C.UTF-8")
        putAll(Toolbox.environment(dirs, config, workspace, network, dns))
    }
}
