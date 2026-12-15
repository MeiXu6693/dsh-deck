package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The installation belongs to this exact store generation. A prepared base alone is never DSH. */
internal data class DshSelection(
    val generation: String,
    val id: String,
    val identity: HarnessRuntimeIdentity,
) {
    init {
        require(id.matches(Regex("[a-f0-9]{32}")))
        require(identity.payloadSha256.matches(Regex("[a-f0-9]{64}")))
        require(identity.version.matches(DshInstall.version))
    }

    val root get() = "/opt/deck-releases/$id"

    fun save(file: File) {
        val value = buildJsonObject {
            put("generation", generation)
            put("id", id)
            put("version", identity.version)
            put("sha256", identity.payloadSha256)
            put("channel", identity.channel.tag)
        }
        val tmp = Files.createTempFile(file.parentFile.toPath(), "dsh-", ".tmp")
        try {
            tmp.toFile().writeText(value.toString())
            Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    companion object {
        fun load(file: File, generation: String): DshSelection? = runCatching {
            if (!file.isFile || file.length() > 2048) return null
            val row = Json.parseToJsonElement(file.readText()).jsonObject
            fun field(name: String) = row.getValue(name).jsonPrimitive.content
            if (generation != field("generation")) return null
            DshSelection(generation, field("id"), HarnessRuntimeIdentity(
                field("version"), field("sha256"), checkNotNull(HarnessChannel.fromTag(field("channel"))),
            ))
        }.getOrNull()
    }
}

internal object DshInstall {
    val version = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")

    fun manifest(selected: String): ByteArray {
        require(selected.matches(version))
        return buildJsonObject {
            put("private", true)
            put("dependencies", buildJsonObject {
                put("@deepseek-ai/dsh", selected)
                put(HarnessPluginBootstrap.bundleName, "latest")
                put("pnpm", "11.29.0")
                put("koffi", BundledRuntime.KOFFI_VERSION)
            })
            put("overrides", buildJsonObject { put("koffi", BundledRuntime.KOFFI_VERSION) })
        }.toString().encodeToByteArray()
    }

    const val NPM_PATH = "/npm/-/npm-11.21.3.tgz"
    const val NPM_SHA512 = "5Cf+jE+XctbhH/zjOOqXC+ity7eec/Tkk4Ql38tf6w+1htp2wYPHmE4c1R1Es3DY227Ac14+SLrlYJwkBicbTg=="

    fun proxy(override: String, registry: String, selector: java.net.ProxySelector? = java.net.ProxySelector.getDefault()): String {
        if (override.isNotBlank()) return override
        val choice = selector?.select(java.net.URI(registry))?.firstOrNull() ?: return ""
        if (choice.type() != java.net.Proxy.Type.HTTP) return ""
        val addr = choice.address() as? java.net.InetSocketAddress ?: return ""
        return java.net.URI("http", null, addr.hostString, addr.port, null, null, null).toASCIIString()
    }

    val unpack = """
        set -e
        mkdir -p bin .home .npm-cli
        /bin/tar -xzf npm.tgz -C .npm-cli
        chmod 755 .npm-cli/package/bin/npm-cli.js .npm-cli/package/bin/npx-cli.js
        ln -s ../.npm-cli/package/bin/npm-cli.js bin/npm
        ln -s ../.npm-cli/package/bin/npx-cli.js bin/npx
        rm npm.tgz
        ./bin/npm --version
    """.trimIndent()

    fun npm(registry: String) = listOf(
        "./bin/npm", "install", "--registry", registry, "--ignore-scripts", "--include=optional",
        "--libc=musl", "--no-audit", "--no-fund", "--no-progress", "--color=false", "--loglevel=http",
        "--fetch-retries=1", "--fetch-timeout=60000", "--maxsockets=6", "--prefer-offline",
    )

    // Run with the new directory as cwd. Never expose this installation until the
    // package version, native module, CLI and Deck integration all pass.
    val verify = """
        const fs = require('node:fs')
        const pkg = require('./node_modules/@deepseek-ai/dsh/package.json')
        if (pkg.version !== process.argv[1] || pkg.name !== '@deepseek-ai/dsh') process.exit(41)
        const k = require('koffi')
        if (k.version !== process.argv[2] ||
            !Object.keys(require.cache).some(p => p.endsWith('/musl_arm64/koffi.node'))) process.exit(42)
        fs.accessSync('./node_modules/@deepseek-ai/dsh/lib/bin.js')
        const bridge = require('./node_modules/dsh-deck-bridge/package.json')
        if (bridge.name !== 'dsh-deck-bridge' || !bridge.dsh?.bundle?.patch) process.exit(43)
        fs.accessSync('./node_modules/.bin/pnpm', fs.constants.X_OK)
        fs.accessSync('./node_modules/dsh-deck-bridge/lib/index.js')
        fs.accessSync('./node_modules/dsh-deck-bridge/cordis.patch.yml')
        const hash = require('node:crypto').createHash('sha256').update(fs.readFileSync('package-lock.json')).digest('hex')
        fs.writeFileSync('verified.sha256', hash, {flag:'wx'})
    """.trimIndent()
}
