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
    val upstream: Archive,
    val swr: Archive,
    val swrUrl: String,
    val rootfsUrls: List<String>,
    val nodeUrls: List<String>,
) {
    data class Archive(val sha256: String, val bytes: Long)

    fun rootfsArchive(url: String): Archive {
        require(url in rootfsUrls)
        return if (url == swrUrl) swr else upstream
    }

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
            val registries = rootfs.strings("registries")
            require(registries == listOf("https://docker.1ms.run")) {
                "Unapproved Debian registry"
            }
            val prefixes = rootfs.strings("mirrorPrefixes")
            require(prefixes == listOf("https://gh-proxy.com", "https://ghproxy.net"))
            val upstream = rootfs.archive()
            val swr = rootfs.objectValue("swr")
            val repository = swr.string("repository")
            require(repository == "https://swr.cn-north-4.myhuaweicloud.com/v2/ddn-k8s/docker.io/debian")
            val mirror = swr.archive()
            require(upstream.sha256 != mirror.sha256)
            require(SHA256.matches(rootfs.string("tarSha256")))
            require(rootfs.string("previousSha256") == "dfb68c024d5cdf4872bb7f0be8d63874aa6d0b7a0050f1b06169573e34ea543a")
            val swrUrl = "$repository/blobs/sha256:${mirror.sha256}"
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
                upstream = upstream,
                swr = mirror,
                swrUrl = swrUrl,
                rootfsUrls = listOf(swrUrl) + registries.map { "$it/v2/library/debian/blobs/sha256:${upstream.sha256}" } +
                    url + prefixes.map { "$it/$url" },
                nodeUrls = listOf(nodeUrl) + bases.map { it + nodeUrl.removePrefix("https://nodejs.org/dist") },
                nodeDist = NodeDist(nodeUrl, version, nodeSha, nodeBytes),
            )
        }

        private fun JsonObject.archive(): Archive {
            val sha = string("sha256")
            val size = long("bytes")
            require(SHA256.matches(sha)) { "Invalid rootfs digest" }
            require(size in 1L..(128L shl 20)) { "Invalid rootfs size" }
            return Archive(sha, size)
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
