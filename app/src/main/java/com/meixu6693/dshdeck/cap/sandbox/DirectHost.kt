package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import java.io.File

/**
 * 不经过 PRoot、也不经过 abwrap 的宿主启动器。
 *
 * 之前用 abwrap 的 mount namespace 把 /opt 映射出来,但 namespace 里 musl 解析不了 DNS,
 * 而且 seccomp 会让 node SIGSYS。这里改成:直接把 /opt/... 这类路径换成 App 里的真实路径,
 * host 就是普通 App 进程 —— 网络正常、没有 ptrace,嵌套 spawn 自然也不会杀 tracee。
 */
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

    /** 把 guest 约定路径换成本机真实路径。 */
    fun rewrite(value: String, runtime: File?, config: File?, home: File?, workspace: File?): String {
        var out = value
        // /data/user/0 与 /data/data 是同一个目录,但进程 getcwd() 解析成后者。
        // 已保存的状态里可能写着前一种形式,先统一成 canonical,避免 workspace 归属比较失败。
        for (file in listOfNotNull(runtime, config, home, workspace)) {
            val canonical = file.canonicalPath
            if (file.path != canonical) out = out.replace(file.path, canonical)
        }
        runtime?.let { out = out.replace("/opt/deck-harness", it.canonicalPath) }
        config?.let { out = out.replace("/opt/deck-config", it.canonicalPath) }
        home?.let { out = out.replace("/opt/deck-dsh-home", it.canonicalPath) }
        workspace?.let { out = out.replace("/workspace", it.canonicalPath) }
        return out
    }

    /** 启动命令:musl loader 直接加载 node,arg0 之后按真实路径改写。 */
    fun command(
        dirs: SandboxDirs,
        runtime: File,
        config: File,
        home: File?,
        workspace: File,
        argv: List<String>,
    ): List<String> = buildList {
        val bionic = File(dirs.nativeDir, "libnodebionic.so")
        if (bionic.isFile) {
            // bionic 版 node:直接 exec,不经过 musl loader(App 进程的 seccomp 不认 musl)。
            add(bionic.path)
            if (File(dirs.root, "direct-probe").isFile) {
                add("-e"); add("console.error('bionic-ok')")
            } else {
                argv.drop(1).forEach { add(rewrite(it, runtime, config, home, workspace)) }
            }
        } else {
            add(File(dirs.nativeDir, "libdeckmusl.so").path)
            add(File(runtime, "bin/node").takeIf(File::isFile)?.path ?: File(dirs.rootfs, "usr/bin/node").path)
            if (File(dirs.root, "direct-probe").isFile) {
                add("-e"); add("console.error('probe-ok')")
            } else {
                argv.drop(1).forEach { add(rewrite(it, runtime, config, home, workspace)) }
            }
        }
    }.also { android.util.Log.i("DeckDirect", "host cmd=" + it.joinToString(" ")) }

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
    ): Map<String, String> = buildMap {
        // 没有 namespace:NODE_OPTIONS、DECK_* 这类环境变量里同样写着 /opt/... 的 guest 路径,
        // 直跑前一并换成 App 里的真实路径(只换值,不改名字)。
        for ((key, value) in extra) put(key, rewrite(value, runtime, config, home, workspace))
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
        val toolbox = File(dirs.root, "toolbox")
        val toolboxBin = File(toolbox, "bin")
        val bash = File(toolboxBin, "bash")
        val hasBash = bash.isFile && bash.canExecute()
        put("PATH", (if (hasBash) toolboxBin.path + ":" else "") + "/system/bin:/system/xbin")
        if (File(toolbox, "usr/lib/python3.14/os.py").isFile) put("PYTHONHOME", File(toolbox, "usr").path)
        if (hasBash) {
            // DSH 的交互终端从 SHELL 取默认 shell，避免回退到 Termux 的账号配置。
            put("SHELL", bash.absolutePath)
            put("DECK_TERMINAL_BASH", bash.canonicalPath)
        }
    }
}
