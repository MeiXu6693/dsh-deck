package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.*
import org.junit.Test

class RuntimeRecipeTest {
    @Test fun shipsOnlyHttpsRepositoriesAndPackageArguments() {
        val source = java.io.File("../app/src/main/assets/appine/MANIFEST.json").readText()
        val recipe = RuntimeRecipe.parse(source)
        val version = recipe.nodeDist.version
        assertTrue("bubblewrap" in recipe.packages)
        assertTrue(recipe.rootfsUrl.endsWith("trixie/oci/blobs/rootfs.tar.gz"))
        assertTrue(recipe.mirrors.all { it.startsWith("https://") })
        with(recipe) {
            assertEquals(swrUrl, rootfsUrls.first())
            assertTrue(swrUrl.endsWith("/blobs/sha256:" + swr.sha256))
            assertEquals(swr, rootfsArchive(swrUrl))
            assertNotEquals(upstream, swr)
            assertTrue(rootfsUrls.any { it.endsWith("/blobs/sha256:" + upstream.sha256) })
            assertTrue(rootfsUrls.contains(rootfsUrl))
            rootfsUrls.drop(1).forEach { url ->
                assertEquals(upstream, rootfsArchive(url))
                assertTrue(url.endsWith(rootfsUrl) || url.endsWith("/blobs/sha256:" + upstream.sha256))
            }
            assertThrows(IllegalArgumentException::class.java) { rootfsArchive("https://other.example/") }
            assertEquals(nodeDist.url, nodeUrls.first())
            assertEquals(nodeUrls.size, nodeUrls.distinct().size)
            assertTrue(nodeUrls.all { it.endsWith("/v$version/node-v$version-linux-arm64.tar.xz") })
        }
        for ((old, new) in listOf(
            "swr.cn-north-4.myhuaweicloud.com" to "untrusted.example",
            "ddn-k8s/docker.io/debian" to "ddn-k8s/docker.io/other",
            recipe.swr.bytes.toString() to "0", recipe.upstream.sha256 to "invalid",
            "docker.1ms.run" to "other.example",
            "gh-proxy.com" to "other.example", "mirrors.ustc.edu.cn" to "other.example",
            "https://" to "http://", "https://deb." to "http://deb.", "trixie/oci/" to "../",
            "bash" to "--allow-untrusted", version to "24.0.0", "bash" to "npm",
            "glibc" to "musl", "nodejs.org" to "nodejs.org.invalid", "147" to "137",
            "debian13-node26-r1" to "debian13-node26-lab1",
        )) {
            assertTrue(source.contains(old))
            assertThrows(IllegalArgumentException::class.java) { RuntimeRecipe.parse(source.replace(old, new)) }
        }
    }
}
