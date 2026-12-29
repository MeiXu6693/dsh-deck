package com.meixu6693.dshdeck.harness

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Package versions and guest commands. No Android I/O or activation. */
object DshInstall {
    const val BUNDLE_NAME = "dsh-deck-bridge"
    private val bundleChildren = setOf("dsh-cua-android", "dsh-deck-touch")
    private const val DSH = "@deepseek-ai/dsh"
    const val LOCK_ASSET = "harness/package-lock.json"
    const val REGISTER_ASSET = "harness/deck-register-bundle.cjs"
    const val LOCK_LIMIT = 2 shl 20
    val version = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")

    class Plan(val manifest: ByteArray, val lock: ByteArray?, val pins: String)

    data class Bundle(val release: String, val integrity: String, val children: Map<String, String>) {
        init {
            require(version.matches(release) && integrity.matches(Regex("sha512-[A-Za-z0-9+/]{86}==")))
            require(children.keys == bundleChildren) { "Unexpected Android Use components" }
            require(children.values.all(version::matches)) { "Android Use must declare exact component versions" }
        }
    }

    private fun verifiedPackages(bytes: ByteArray, pin: String): JsonObject {
        require(bytes.size in 1..LOCK_LIMIT)
        val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(actual == pin) { "Install lock digest mismatch" }
        val lock = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        require(lock.getValue("lockfileVersion").jsonPrimitive.content == "3")
        return lock.getValue("packages").jsonObject
    }

    /** Retain the verified seed on DSH changes. The profile owns subsequent plugin updates. */
    fun installedBundle(bytes: ByteArray, digest: String): Bundle = bundle(verifiedPackages(bytes, digest))

    private fun bundle(packages: JsonObject): Bundle {
        val path = "node_modules/$BUNDLE_NAME"
        val pkg = packages.getValue(path).jsonObject
        val children = pkg.getValue("bundleDependencies").jsonArray.map { it.jsonPrimitive.content }
        val dependencies = pkg.getValue("dependencies").jsonObject
        require(children.size == bundleChildren.size && children.toSet() == bundleChildren &&
            dependencies.keys == bundleChildren) { "Unexpected Android Use components" }
        return Bundle(pkg.getValue("version").jsonPrimitive.content, pkg.getValue("integrity").jsonPrimitive.content,
            children.associateWith { child ->
                val installed = packages.getValue("$path/node_modules/$child").jsonObject.getValue("version")
                require(installed == dependencies.getValue(child)) { "Android Use component version mismatch" }
                installed.jsonPrimitive.content
            })
    }

    /** The build lock is a baseline. The installer supplies a registry or previously verified seed. */
    fun plan(selected: String, bytes: ByteArray, pin: String, seed: Bundle? = null): Plan {
        require(selected.matches(version))
        val packages = verifiedPackages(bytes, pin)
        val root = packages.getValue("").jsonObject.getValue("dependencies").jsonObject
        require(root.keys == setOf(DSH, BUNDLE_NAME, "pnpm", "koffi"))
        val sameDsh = root.getValue(DSH).jsonPrimitive.content == selected
        val baseline = bundle(packages)
        val chosen = seed ?: baseline
        val locked = sameDsh && chosen == baseline
        val dependencies = buildJsonObject {
            root.forEach { (name, value) ->
                require(value.jsonPrimitive.content.matches(version))
                put(name, when (name) {
                    DSH -> selected
                    BUNDLE_NAME -> chosen.release
                    else -> value.jsonPrimitive.content
                })
            }
        }
        val children = buildJsonObject {
            chosen.children.forEach { (name, release) -> put(name, release) }
        }
        val manifest = buildJsonObject {
            put("name", "deck-runtime")
            put("private", true)
            put("dependencies", dependencies)
            put("overrides", buildJsonObject { put("koffi", root.getValue("koffi")) })
        }
        val pins = buildJsonObject {
            put("dependencies", dependencies)
            put("children", children)
            put("integrity", buildJsonObject {
                for (name in root.keys) {
                    if (name == BUNDLE_NAME) put(name, chosen.integrity)
                    else if (sameDsh || name != DSH) put(name, packages.getValue("node_modules/$name").jsonObject.getValue("integrity"))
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

    fun npm(registry: String, locked: Boolean = false, refresh: Boolean = false) = listOf(
        "./bin/npm", if (locked) "ci" else "install", "--registry", registry, "--ignore-scripts", "--include=optional",
        "--no-audit", "--no-fund", "--no-progress", "--color=false", "--loglevel=http",
        "--fetch-retries=1", "--fetch-timeout=60000", "--maxsockets=16",
        if (refresh && !locked) "--prefer-online" else "--prefer-offline",
        "--timing", "--no-update-notifier", "--replace-registry-host=npmjs",
    )
}
