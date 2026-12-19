package com.meixu6693.dshdeck.harness

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Package versions and guest commands. No Android I/O or activation. */
object DshInstall {
    const val KOFFI_VERSION = "3.1.3"
    const val BUNDLE_NAME = "dsh-deck-bridge"
    const val BUNDLE_VERSION = "0.6.5"
    const val ANDROID_USE_VERSION = "0.1.2"
    val version = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")

    fun manifest(selected: String, bundleName: String): ByteArray {
        require(selected.matches(version))
        return buildJsonObject {
            put("name", "deck-runtime")
            put("private", true)
            put("dependencies", buildJsonObject {
                put("@deepseek-ai/dsh", selected)
                put(bundleName, BUNDLE_VERSION)
                put("pnpm", "11.29.0")
                put("koffi", KOFFI_VERSION)
            })
            put("overrides", buildJsonObject {
                put("koffi", KOFFI_VERSION)
                // This bundled peer range excludes the rc.4 already provided by DSH.
                if (selected == "0.3.0-rc.4") {
                    put("dsh-deck-phone@0.2.0", buildJsonObject { put("@deepseek-ai/dsh-mcp-client", selected) })
                }
            })
        }.toString().encodeToByteArray()
    }

    const val LOCK_ASSET = "harness/package-lock.json"
    const val LOCK_LIMIT = 1 shl 20

    /** A different dist-tag uses normal resolution. Corrupt matching inputs must fail closed. */
    fun matchesLock(bytes: ByteArray, pin: String, selected: String): Boolean {
        require(bytes.size in 1..LOCK_LIMIT)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == pin) { "Install lock digest mismatch" }
        val lock = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(lock.getValue("lockfileVersion").jsonPrimitive.content == "3")
        val root = lock.getValue("packages").jsonObject.getValue("").jsonObject
        val expected = Json.parseToJsonElement(manifest(selected, BUNDLE_NAME).decodeToString()).jsonObject
        return root.getValue("dependencies") == expected.getValue("dependencies")
    }

    const val NPM_VERSION = "11.21.3"
    const val NPM_PATH = "/npm/-/npm-$NPM_VERSION.tgz"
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

    fun npm(registry: String, locked: Boolean = false) = listOf(
        "./bin/npm", if (locked) "ci" else "install", "--registry", registry, "--ignore-scripts", "--include=optional",
        "--no-audit", "--no-fund", "--no-progress", "--color=false", "--loglevel=http",
        "--fetch-retries=1", "--fetch-timeout=60000", "--maxsockets=16", "--prefer-offline",
        "--timing", "--no-update-notifier", "--replace-registry-host=npmjs",
    )

    // Run with the new directory as cwd. Never expose this installation until the
    // package version, native module, CLI and Deck integration all pass.
    val verify = """
        const fs = require('node:fs')
        const pkg = require('./node_modules/@deepseek-ai/dsh/package.json')
        if (pkg.version !== process.argv[1] || pkg.name !== '@deepseek-ai/dsh') process.exit(41)
        const k = require('koffi')
        if (k.version !== process.argv[2] ||
            !Object.keys(require.cache).some(p => p.endsWith('/linux_arm64/koffi.node'))) process.exit(42)
        fs.accessSync('./node_modules/@deepseek-ai/dsh/lib/bin.js')
        const bridge = require('./node_modules/dsh-deck-bridge/package.json')
        if (bridge.version !== "$BUNDLE_VERSION" || bridge.name !== 'dsh-deck-bridge' || !bridge.dsh?.bundle?.patch) process.exit(43)
        fs.accessSync('./node_modules/.bin/pnpm', fs.constants.X_OK)
        fs.accessSync('./node_modules/dsh-deck-bridge/lib/index.js')
        fs.accessSync('./node_modules/dsh-deck-bridge/cordis.patch.yml')
        for (const child of ['dsh-cua-android', 'dsh-deck-touch', 'dsh-deck-phone']) {
          const base = './node_modules/dsh-deck-bridge/node_modules/' + child
          const manifest = require(base + '/package.json')
          if (manifest.name !== child || (child === "dsh-cua-android" && manifest.version !== "$ANDROID_USE_VERSION")) process.exit(44)
          fs.accessSync(base + '/lib/index.js')
        }
        const patch = fs.readFileSync('./node_modules/dsh-deck-bridge/cordis.patch.yml', 'utf8')
        for (const child of ['dsh-cua-android', 'dsh-deck-touch', 'dsh-deck-phone']) {
          const rows = patch.split(/\r?\n/).filter(line => new RegExp('^\\s*-?\\s*name:\\s*' + child + '\\s*$').test(line))
          if (rows.length !== 1) process.exit(45)
        }
        const hash = require('node:crypto').createHash('sha256').update(fs.readFileSync('package-lock.json')).digest('hex')
        fs.writeFileSync('verified.sha256', hash, {flag:'wx'})
    """.trimIndent()
}
