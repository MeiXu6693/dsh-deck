package com.meixu6693.dshdeck.harness

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Package versions and guest commands. No Android I/O or activation. */
object DshInstall {
    const val BUNDLE_NAME = "dsh-deck-bridge"
    private const val DSH = "@deepseek-ai/dsh"
    const val LOCK_ASSET = "harness/package-lock.json"
    const val REGISTER_ASSET = "harness/deck-register-bundle.cjs"
    const val LOCK_LIMIT = 2 shl 20
    val version = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")

    class Plan(val manifest: ByteArray, val lock: ByteArray?, val pins: String)

    /** Take the package set from the APK's verified lock. Only DSH follows the chosen tag. */
    fun plan(selected: String, bytes: ByteArray, pin: String): Plan {
        require(selected.matches(version) && bytes.size in 1..LOCK_LIMIT)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == pin) { "Install lock digest mismatch" }
        val lock = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(lock.getValue("lockfileVersion").jsonPrimitive.content == "3")
        val packages = lock.getValue("packages").jsonObject
        val root = packages.getValue("").jsonObject.getValue("dependencies").jsonObject
        require(root.keys == setOf(DSH, BUNDLE_NAME, "pnpm", "koffi"))
        val locked = root.getValue(DSH).jsonPrimitive.content == selected
        val dependencies = buildJsonObject {
            root.forEach { (name, value) ->
                require(value.jsonPrimitive.content.matches(version))
                put(name, if (name == DSH) selected else value.jsonPrimitive.content)
            }
        }
        val bundle = "node_modules/$BUNDLE_NAME"
        val children = buildJsonObject {
            for (child in packages.getValue(bundle).jsonObject.getValue("bundleDependencies").jsonArray) {
                val name = child.jsonPrimitive.content
                val entry = packages.getValue("$bundle/node_modules/$name").jsonObject
                put(name, entry.getValue("version"))
            }
        }
        val manifest = buildJsonObject {
            put("name", "deck-runtime")
            put("private", true)
            put("dependencies", dependencies)
            put("overrides", buildJsonObject {
                put("koffi", root.getValue("koffi"))
                // Some published bundles ship a disabled phone plugin with a narrower peer range.
                val phone = children["dsh-deck-phone"]?.jsonPrimitive?.content
                if (locked && phone != null) {
                    put("dsh-deck-phone@$phone", buildJsonObject { put("@deepseek-ai/dsh-mcp-client", selected) })
                }
            })
        }
        val pins = buildJsonObject {
            put("dependencies", dependencies)
            put("children", children)
            put("integrity", buildJsonObject {
                for (name in root.keys) {
                    if (locked || name != DSH) put(name, packages.getValue("node_modules/$name").jsonObject.getValue("integrity"))
                }
            })
        }
        return Plan(manifest.toString().encodeToByteArray(), bytes.takeIf { locked }, pins.toString())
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
}
