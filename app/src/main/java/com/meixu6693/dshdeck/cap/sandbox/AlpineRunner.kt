package com.meixu6693.dshdeck.cap.sandbox

import java.io.File
import java.util.concurrent.TimeUnit

/** One Alpine view for a command and every program it starts. No host root bind. */
internal object AlpineRunner {
    data class Bind(val host: File, val path: String, val writable: Boolean = false)
    data class Terminal(val cols: Int, val rows: Int, val sizeFile: File? = null, val reportPid: Boolean = false)

    private val roots = listOf("bin", "sbin", "lib", "usr", "etc", "var")
    private val devices = listOf("/dev/null", "/dev/zero", "/dev/urandom", "/dev/random", "/dev/tty")
    private const val LD = "/deck/ld-musl"
    private val landlock = mutableMapOf<File, Int>()

    // Probe in a separate executable. Some Android app syscall filters deliver SIGSYS
    // for an unknown syscall. Never attempt such a probe in the app process.
    @Synchronized
    fun landlockAbi(dirs: SandboxDirs): Int {
        val runner = dirs.lib("libabwrap.so")
        return landlock.getOrPut(runner) {
            if (!runner.canExecute()) return@getOrPut 0
            val proc = ProcessBuilder(runner.path, "--deck-landlock-abi").apply { environment().clear() }.start()
            try {
                check(proc.waitFor(5, TimeUnit.SECONDS)) { "Landlock probe timed out" }
                if (proc.exitValue() == 159) return@getOrPut 0
                check(proc.exitValue() == 0) { "Landlock probe failed (exit ${proc.exitValue()})" }
                proc.inputStream.bufferedReader().use { it.readText().trim().toInt().coerceAtLeast(0) }
            } finally {
                proc.destroy()
            }
        }
    }

    fun environment(dirs: SandboxDirs, bridge: Boolean = false): Map<String, String> = buildMap {
        put("DECK_MUSL_MODE", "1")
        if (landlockAbi(dirs) >= 3) put("DECK_REQUIRE_LANDLOCK", "1")
        if (bridge) put("DECK_LOCAL_BRIDGE", "1")
        put("PATH", ProcRunner.PATH)
        put("HOME", "/tmp")
        put("TMPDIR", "/tmp")
        put("LANG", "C.UTF-8")
        put("SHELL", "/bin/bash")
        put("TZ", ProcRunner.timezone())
        put("HISTFILE", "/dev/null")
        put("SSL_CERT_FILE", "/etc/ssl/certs/ca-certificates.crt")
    }

    /** Only the fixed apk invocation may change Alpine's package database. */
    fun argv(
        dirs: SandboxDirs,
        state: File,
        cwd: String,
        command: List<String>,
        binds: List<Bind>,
        network: Boolean,
        timeout: Int,
        readOnly: Boolean = false,
        terminal: Terminal? = null,
        packages: List<String> = emptyList(),
    ): List<String> = buildList {
        val installing = packages.isNotEmpty()
        if (installing) {
            require(command.isEmpty() && terminal == null && network && !readOnly)
            require(binds.none { it.writable } && packages.size <= 32 && packages.all(PACKAGE::matches))
        } else {
            require(command.isNotEmpty())
        }
        require(!readOnly || binds.none { it.writable })
        add(dirs.lib("libdeckrun.so").path)
        if (timeout > 0) addAll(listOf("--timeout", timeout.toString()))
        // 512 tasks of headroom: a Go program (gh) needs tens of threads, and
        // RLIMIT_NPROC counts every thread of the app uid, not just this tree.
        addAll(listOf("--net", if (network) "on" else "off", "--nice", "10", "--max-procs", "512", "--max-file-mb", "512"))
        if (terminal != null) {
            require(terminal.cols in 1..1000 && terminal.rows in 1..1000)
            addAll(listOf("--pty", "--pty-cols", terminal.cols.toString(), "--pty-rows", terminal.rows.toString()))
            terminal.sizeFile?.let { addAll(listOf("--pty-size", it.path)) }
        }
        addAll(listOf("--", dirs.lib("libabwrap.so").path, "--backend", "seccomp", "--state-dir", state.path,
            "--log", "stderr", "--quiet", "--die-with-parent"))
        // abwrap sends the child PID before letting the shell execute. The socket server
        // consumes this first line itself, so no command output can masquerade as a PID.
        if (terminal?.reportPid == true) addAll(listOf("--info-fd", "1"))
        // A rootfs bind at / would swallow the synthetic ancestors of real work paths.
        for (name in roots) {
            addAll(listOf(if (installing) "--bind" else "--ro-bind", File(dirs.rootfs, name).path, "/$name"))
        }
        for (device in devices) if (File(device).exists()) addAll(listOf("--ro-bind", device, device))
        addAll(listOf("--ro-bind", dirs.lib("libdeckmusl.so").path, LD, "--proc", "/proc", "--tmpfs", "/tmp"))
        if (readOnly) addAll(listOf("--remount-ro", "/tmp"))
        if (installing) addAll(listOf("--tmpfs", "/run"))
        for (entry in binds) {
            require(entry.path.startsWith('/') && entry.path != "/" && entry.path != "/data")
            addAll(listOf(if (entry.writable) "--bind" else "--ro-bind", entry.host.path, entry.path))
        }
        for (key in listOf("DECK_MUSL_MODE", "DECK_REQUIRE_LANDLOCK", "DECK_LOCAL_BRIDGE")) addAll(listOf("--unsetenv", key))
        addAll(listOf("--chdir", if (installing) "/tmp" else cwd, "--", LD))
        if (installing) {
            addAll(listOf("--argv0=apk", "/sbin/apk", "--repositories-file", "/deck/repositories",
                "--no-scripts", "--no-commit-hooks", "--no-chown", "add"))
            addAll(packages)
        } else if (command.first() == "/bin/bash") {
            add("--argv0=bash")
            addAll(command)
        } else {
            // env resolves virtual PATH and preserves argument boundaries, including shebangs.
            addAll(listOf("--argv0=env", "/usr/bin/env", "--"))
            addAll(command)
        }
    }

    val PACKAGE = Regex("""[a-z0-9][a-z0-9+_.-]{0,95}""")
}
