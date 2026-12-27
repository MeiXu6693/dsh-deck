package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.harness.DshInstall
import com.meixu6693.dshdeck.net.MirrorDownload
import com.meixu6693.dshdeck.settings.NetProxyStore
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import okhttp3.OkHttpClient

/** Oronix's Alpine stage zero plus a headless subset of its pinned Nixpkgs. */
internal class JanuxBootstrap(private val context: Context) {
    private val state = SandboxState.get(context)
    private val dirs = SandboxDirs(context)
    private val proxy get() = NetProxyStore.get(context).get()

    fun bundle(variant: BundledRuntime.Variant): RuntimeBundle {
        val archive = File(dirs.root, "alpine-" + variant.sha256 + ".part")
        return RuntimeBundle(
            variant.version, variant.sha256, 1024L shl 20, 200_000,
            open = {
                check(state.networkAllowed)
                dirs.root.mkdirs()
                val pin = RuntimeArchive(archive, variant.bytes, variant.sha256)
                if (!pin.verified()) fetch(archive, variant.bytes, pin)
                archive.inputStream()
            },
            abi = variant.abi, bytes = variant.bytes,
            initialize = { store ->
                initialize(store)
                archive.delete()
            },
        )
    }

    private suspend fun fetch(file: File, bytes: Long, pin: RuntimeArchive) {
        val builder = OkHttpClient.Builder().followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
        val client = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
        try {
            MirrorDownload.transfer(
                client, MIRRORS.map { "$it/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz" }, "Deck/Janux",
                target = { MirrorDownload.Target(file, bytes) },
                verify = { if (!pin.verified()) throw IOException("Alpine archive SHA-256 mismatch") },
                allowed = { check(state.networkAllowed) },
            ) { p ->
                RuntimePreparer.report(RuntimeProgress(
                    percent = (p.bytes * 100 / bytes).toInt().coerceIn(0, 100),
                    mirror = p.host, receivedBytes = p.bytes, totalBytes = p.total, bytesPerSecond = p.speed,
                ))
            }
        } catch (failure: IOException) {
            throw RuntimeDownloadFailure("Alpine bootstrap download failed", failure)
        }
    }

    private suspend fun initialize(store: File) {
        val guest = SharedGuestRuntime.isolated()
        suspend fun phase(name: String, script: String, url: String? = null, attempt: Int = 1, nix: Boolean = false) {
            if (url != null) check(state.networkAllowed)
            val env = GuestEnvironment.base(network = url != null, proxy = url?.let { DshInstall.proxy(proxy, it) }.orEmpty())
            var progress = RuntimeProgress(
                mirror = url?.substringAfter("://")?.substringBefore('/'), attempt = attempt,
                stage = if (nix) RuntimeStage.FETCH else when (url) {
                    null -> RuntimeStage.VERIFY
                    in MIRRORS -> RuntimeStage.INDEX
                    else -> RuntimeStage.FETCH
                },
            )
            RuntimePreparer.report(progress)
            val result = guest.run(store, listOf("/bin/sh", "-ec", script), "/", env, 600_000) { line ->
                progress = JanuxProgress.parse(progress, line)
                RuntimePreparer.report(progress)
            }
            if (result.timedOut || result.exitCode != 0) {
                // Never forward installer output that might contain private proxy configuration.
                val reason = name + " failed (exit " + result.exitCode + ", timeout=" + result.timedOut + ")"
                if (url != null) throw RuntimeDownloadFailure(reason)
                throw IOException(reason)
            }
        }
        try {
            guest.writeFile(store, "/etc/resolv.conf", SandboxDns.resolvConfFor(context), 420)
            guest.writeFile(store, "/etc/ssl/certs/ca-certificates.crt", systemTrustPem(), 420)
            guest.writeFile(store, "/etc/nix/nix.conf", "max-jobs = 0\nrequire-sigs = true\n".encodeToByteArray(), 420)
            guest.writeFile(store, "/etc/target/.deck", byteArrayOf(), 420)
            for ((index, mirror) in MIRRORS.withIndex()) {
                val repositories = "$mirror/main\n$mirror/community\n"
                guest.writeFile(store, "/etc/apk/repositories", repositories.encodeToByteArray(), 420)
                try {
                    phase("Alpine packages", ALPINE_INIT, mirror, index + 1)
                    break
                } catch (failure: RuntimeDownloadFailure) {
                    if (mirror == MIRRORS.last()) throw failure
                }
            }
            // This headless profile belongs only to Janux. Never overwrite an apk-owned binary.
            val bwrap = context.assets.open("janux/bwrap").use { it.readBytes() }
            val hash = MessageDigest.getInstance("SHA-256").digest(bwrap).joinToString("") { "%02x".format(it) }
            if (bwrap.size.toLong() != BuildConfig.JANUX_BWRAP_BYTES || hash != BuildConfig.JANUX_BWRAP_SHA) {
                throw IOException("Janux Bubblewrap integrity check failed")
            }
            guest.writeFile(store, "/usr/bin/bwrap", bwrap, 493)
            // The build pins the entire ZIP. Nix additionally checks each upstream signature.
            phase("Nix cache directory", "mkdir /tmp/deck-cache && mkdir /tmp/deck-cache/nar")
            ZipInputStream(context.assets.open("janux/nix.zip").buffered()).use { zip ->
                while (true) {
                    val name = zip.nextEntry?.name ?: break
                    check(CACHE_ENTRY.matches(name))
                    guest.writeFile(store, "/tmp/deck-cache/$name", zip.readBytes(), 420)
                }
            }
            phase("Nix binary cache", NIX_INIT, nix = true)
            phase("Janux tools", CHECK_TOOLS)
        } finally {
            guest.shutdownAll()
        }
    }

    private companion object {
        val CACHE_ENTRY = Regex("""nix-cache-info|[a-z0-9]{32}[.]narinfo|nar/[a-z0-9]{52}[.]nar[.](xz|zst|bz2)""")
        const val ALPINE = "https://dl-cdn.alpinelinux.org/alpine/v3.21"
        // apk validates repository indexes and packages against the keys in the pinned Alpine image.
        val MIRRORS = listOf("https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21", ALPINE)
        val ALPINE_INIT = """
            mkdir -p /opt/deck /opt/deck-config /opt/deck-dsh-home /workspace /root /run /nix /usr/local/bin
            chmod 1777 /tmp
            apk --timeout 20 update
            apk --timeout 20 add nix ca-certificates bash git coreutils xz tar brotli openssh-client-default curl \
                  github-cli ripgrep jq python3 py3-pillow py3-pypdf findutils grep unzip zip gzip libcap2
            update-ca-certificates
            test ! -e /usr/bin/bwrap && test ! -L /usr/bin/bwrap
        """.trimIndent()

        // aarch64-linux paths from oronix-packages 81c50119, nixpkgs 39b5f66b5e5b20ccd09f8bb68dfb44126068fe94.
        // nix-store verifies the signed closure and cannot compile or evaluate a remote expression.
        val NIX_INIT = """
            node=/nix/store/45i9s963l6gyajpvxl3h1331jskbz6n7-nodejs-slim-26.15.0
            loader=/nix/store/qfd4nwzv75bbp6zbky8rpqqj1ypw48z7-nix-ld-2.0.7
            libc=/nix/store/amkplj84nzrafnrxdczmffbk89pw8h8r-glibc-2.44-79
            bin=/nix/store/4j87bkxs03hp0qnd3h3a6mmfkxyg0dxr-glibc-2.44-79-bin
            gcc=/nix/store/w4w6qsv0fr7y96qnrvcxzxg42xv00r01-gcc-16.2.0-lib
            set -- "${'$'}node" "${'$'}loader" "${'$'}libc" "${'$'}bin" "${'$'}gcc"
            nix-store --max-jobs 0 --option require-sigs true --option substituters file:///tmp/deck-cache \
                --realise "$@"
            rm -rf /tmp/deck-cache
            mkdir -p /nix/var/nix/gcroots/deck /run/current-system/sw/share/nix-ld/lib
            for ref do ln -sT "${'$'}ref" "/nix/var/nix/gcroots/deck/$(basename "${'$'}ref")"; done
            ln -s "${'$'}node/bin/node" /usr/bin/node
            ln -s "${'$'}bin/bin/getconf" /usr/local/bin/getconf
            # npm reads /usr/bin/ldd before consulting the running Node binary.
            # Both default tools describe Nix glibc. Retain Alpine's original for musl executables.
            test ! -e /usr/bin/ldd-musl
            mv /usr/bin/ldd /usr/bin/ldd-musl
            ln -s "${'$'}bin/bin/ldd" /usr/bin/ldd
            ln -s "${'$'}loader/libexec/nix-ld" /lib/ld-linux-aarch64.so.1
            ln -s "${'$'}libc/lib/ld-linux-aarch64.so.1" /run/current-system/sw/share/nix-ld/lib/ld.so
            for lib in "${'$'}gcc"/lib/*.so.*; do ln -s "${'$'}lib" /run/current-system/sw/share/nix-ld/lib/; done
        """.trimIndent()

        val CHECK_TOOLS = """
            for tool in node bash git gh rg python3 tar timeout curl jq bwrap; do
                command -v "${'$'}tool" >/dev/null
                "${'$'}tool" --version >/dev/null
            done
            test -x /usr/bin/ldd-musl
            /usr/bin/ldd --version | grep -F "GNU libc"
            /usr/bin/ldd /usr/bin/node | grep -F "libc.so.6"
            for tool in npm npx pnpm dsh; do
                if command -v "${'$'}tool" >/dev/null; then exit 67; fi
            done
            python3 -B -c 'import PIL, pypdf, sqlite3'
        """.trimIndent()
    }
}

/** Only expose package identifiers, never the installer's raw output or proxy URLs.
 * A package announcement starts a transfer. Leave the final step pending until the process exits. */
internal object JanuxProgress {
    private val apk = Regex("""^\((\d+)/(\d+)\) (?:Installing|Upgrading|Reinstalling) ([A-Za-z0-9+._-]+) """)
    private val total = Regex("""^these (\d+) paths will be fetched""")
    private val path = Regex("""^copying path '/nix/store/[a-z0-9]{32}-([A-Za-z0-9+._-]+)' from """)

    fun parse(previous: RuntimeProgress, line: String): RuntimeProgress {
        apk.find(line)?.destructured?.let { (index, count, pkg) ->
            return item(previous.copy(stage = RuntimeStage.UNPACK), index.toIntOrNull(), count.toIntOrNull(), pkg)
        }
        total.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
            return previous.copy(packagesDone = 0, packagesTotal = it)
        }
        path.find(line)?.groupValues?.get(1)?.let {
            return item(previous, (previous.packagesDone ?: 0) + 1, previous.packagesTotal, it)
        }
        return previous
    }

    private fun item(p: RuntimeProgress, number: Int?, total: Int?, name: String): RuntimeProgress {
        if (total == null || number == null || number !in 1..total) return p.copy(currentPackage = name)
        return p.copy(currentPackage = name, packagesDone = number, packagesTotal = total,
            percent = ((number - 1L) * 100 / total).toInt())
    }
}
