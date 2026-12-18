package com.meixu6693.dshdeck.cap.sandbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The APK provides data only. Package arguments must never be interpreted as package-manager options. */
class RuntimeRecipe private constructor(
    val mirrors: List<String>,
    val packages: List<String>,
    val rootfsUrl: String,
    val nodeDist: NodeDist,
    val rootfsUrls: List<String>,
    val nodeUrls: List<String>,
) {
    data class NodeDist(val url: String, val version: String, val sha256: String, val bytes: Long)

    companion object {
        private val SHA256 = Regex("[0-9a-f]{64}")
        private val PACKAGE = Regex("[a-z0-9][a-z0-9+~.-]*")
        private val FORBIDDEN_PACKAGES = setOf("npm", "npx", "pnpm", "dsh", "koffi", "nodejs", "nodejs-dev")
        private val DEBIAN_ROOTFS = Regex(
            """https://raw\.githubusercontent\.com/debuerreotype/docker-debian-artifacts/[0-9a-f]{40}/trixie/oci/blobs/rootfs\.tar\.gz""",
        )
        private val NODE_VERSION = Regex("""26\.\d+\.\d+""")

        fun parse(text: String): RuntimeRecipe {
            val document = Json.parseToJsonElement(text).jsonObject
            require(document.string("schema") == "2") { "Unsupported runtime recipe schema" }
            require(document.string("abi") == "arm64-v8a") { "Unsupported runtime ABI" }
            require(document.string("libc") == "glibc") { "Expected glibc" }
            require(document.string("distro") == "debian-13-trixie") { "Unsupported Debian recipe distro" }
            require(document.string("activity") == "debian13-node26-r1") { "Unsupported runtime generation" }
            require(document.string("dshInstall") == "npm-on-first-choice") { "Unexpected DSH install mode" }
            require(document.string("node") == "26") { "Unsupported Node major" }
            require(document.string("nodeAbi") == "147") { "Unsupported Node ABI" }
            val mirrors = document.strings("mirrors")
            require(mirrors == listOf(
                "https://deb.debian.org", "https://mirrors.tuna.tsinghua.edu.cn",
                "https://mirrors.ustc.edu.cn", "https://mirrors.aliyun.com",
            )) { "Unapproved Debian mirror" }
            val rootfs = document.objectValue("rootfs")
            val url = rootfs.string("url")
            require(DEBIAN_ROOTFS.matches(url)) { "Unexpected Debian rootfs source" }
            val prefixes = rootfs.strings("mirrorPrefixes")
            require(prefixes == listOf("https://gh-proxy.com", "https://ghproxy.net"))
            val rootfsSha = rootfs.string("sha256")
            require(SHA256.matches(rootfsSha)) { "Invalid rootfs digest" }
            val rootfsBytes = rootfs.long("bytes")
            require(rootfsBytes > 0 && rootfsBytes <= 128L shl 20) { "Invalid rootfs size" }
            val node = document.objectValue("nodeDist")
            val nodeUrl = node.string("url")
            val version = node.string("version")
            require(NODE_VERSION.matches(version)) { "Expected Node 26" }
            require(nodeUrl == "https://nodejs.org/dist/v$version/node-v$version-linux-arm64.tar.xz") {
                "Unexpected Node distribution source"
            }
            val bases = node.strings("mirrorBases")
            require(bases == listOf(
                "https://mirrors.tuna.tsinghua.edu.cn/nodejs-release", "https://mirrors.ustc.edu.cn/node",
            ))
            val nodeSha = node.string("sha256")
            require(SHA256.matches(nodeSha)) { "Invalid Node distribution digest" }
            val nodeBytes = node.long("bytes")
            require(nodeBytes > 0 && nodeBytes <= 128L shl 20) { "Invalid Node distribution size" }
            val packages = document.strings("packages")
            require(packages.isNotEmpty() && packages.distinct() == packages) { "Invalid package list" }
            require(packages.all { PACKAGE.matches(it) && it.substringBefore('~') !in FORBIDDEN_PACKAGES }) {
                "Invalid Debian package argument"
            }
            val required = setOf(
                "bash", "ca-certificates", "curl", "git", "gh", "ripgrep", "jq",
                "python3", "python3-pil", "python3-pypdf", "xz-utils", "tar", "bubblewrap",
            )
            require(packages.containsAll(required)) { "Debian recipe is missing required tools" }
            return RuntimeRecipe(
                mirrors = mirrors,
                packages = packages,
                rootfsUrl = url,
                rootfsUrls = listOf(url) + prefixes.map { "$it/$url" },
                nodeUrls = listOf(nodeUrl) + bases.map { it + nodeUrl.removePrefix("https://nodejs.org/dist") },
                nodeDist = NodeDist(nodeUrl, version, nodeSha, nodeBytes),
            )
        }

        private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
        private fun JsonObject.objectValue(key: String): JsonObject = getValue(key).jsonObject
        private fun JsonObject.long(key: String): Long =
            getValue(key).jsonPrimitive.content.toLongOrNull() ?: throw IllegalArgumentException("Invalid $key")
        private fun JsonObject.strings(key: String): List<String> =
            getValue(key).jsonArray.map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                    ?: throw IllegalArgumentException("Invalid string in $key")
            }
    }
}
