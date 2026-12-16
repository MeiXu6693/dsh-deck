package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.LocalHosts
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** Builds the fixed environment given to guest programs; never inherits the Android process environment. */
object AppineEnvironment {
    val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    val NO_PROXY = LocalHosts.NO_PROXY
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val RESERVED = setOf(
        "PATH", "HOME", "LANG", "TMPDIR", "TZ", "TERM", "SHELL", "HISTFILE",
        "LD_PRELOAD", "LD_LIBRARY_PATH",
        "http_proxy", "https_proxy", "all_proxy", "no_proxy",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
    )

    fun base(
        home: String = "/root",
        network: Boolean,
        proxy: String = "",
        extra: Map<String, String> = emptyMap(),
        terminal: Boolean = false,
    ): Map<String, String> = buildMap {
        put("PATH", PATH)
        put("HOME", home)
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        put("TZ", AppineEnvironment.timezone())
        put("SHELL", "/bin/bash")
        if (terminal) {
            put("TERM", "xterm-256color")
            put("HISTFILE", "/dev/null")
        } else {
            put("TERM", "dumb")
        }
        if (network && proxy.isNotBlank()) {
            for (name in listOf("http_proxy", "https_proxy", "all_proxy")) {
                put(name, proxy)
                put(name.uppercase(), proxy)
            }
            put("no_proxy", NO_PROXY)
            put("NO_PROXY", NO_PROXY)
        }
        // Do not export download mirrors or the app's proxy here: normal guest
        // sessions must leave the user's own npm/pnpm and proxy configuration alone.
        // First-run installers pass their mirror/proxy explicitly to their commands.
        for ((name, value) in extra) {
            require(NAME.matches(name)) { "Invalid environment variable name" }
            require(name !in RESERVED || name == "HOME") { "Environment variable is reserved: $name" }
            require(!value.contains('\u0000')) { "Environment values cannot contain NUL" }
            put(name, value)
        }
    }

    fun timezone(zone: () -> ZoneId = ZoneId::systemDefault): String {
        val z = runCatching(zone).getOrNull() ?: return "UTC"
        val fixed = z as? ZoneOffset ?: z.id.takeIf { it.startsWith("GMT") || it.startsWith("UT") }?.let { z.normalized() as? ZoneOffset }
        val s = fixed?.totalSeconds ?: return z.id
        if (s == 0) return "UTC"
        if (s % 3600 == 0 && s / 3600 in -12..14) return "Etc/GMT" + (if (s > 0) "-" else "+") + kotlin.math.abs(s / 3600)
        val a = kotlin.math.abs(s)
        val hm = String.format(Locale.ROOT, "%02d%02d", a / 3600, a / 60 % 60)
        val posix = String.format(Locale.ROOT, "%02d:%02d", a / 3600, a / 60 % 60) +
            (if (a % 60 != 0) String.format(Locale.ROOT, ":%02d", a % 60) else "")
        return if (s > 0) "<+$hm>-$posix" else "<-$hm>$posix"
    }

    fun array(env: Map<String, String>): Array<String> = env.map { (key, value) ->
        require(!key.contains('=') && !key.contains('\u0000') && !value.contains('\u0000')) { "Invalid environment entry" }
        "$key=$value"
    }.toTypedArray()
}
