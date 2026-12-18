package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.*
import org.junit.Test

class RuntimeRecipeTest {
    @Test fun shipsOnlyHttpsRepositoriesAndPackageArguments() {
        val source = java.io.File("../app/src/main/assets/appine/MANIFEST.json").readText()
        val recipe = RuntimeRecipe.parse(source)
        assertEquals("26.15.0", recipe.nodeDist.version)
        assertTrue("bubblewrap" in recipe.packages)
        assertTrue(recipe.rootfsUrl.endsWith("trixie/oci/blobs/rootfs.tar.gz"))
        assertTrue(recipe.mirrors.all { it.startsWith("https://") })
        val sha = "6bf9dd8e528e8b59aba65241842ec43567ab9ff163d6d444bb4701ece0f11093"
        assertEquals(listOf(
            "https://swr.cn-north-4.myhuaweicloud.com/v2/ddn-k8s/docker.io/debian/blobs/sha256:d75017dde61b0edfe20d80d57540c7039931476d7721d127a7f5c5f5bfd343c3",
            "https://docker.1ms.run/v2/library/debian/blobs/sha256:$sha",
            recipe.rootfsUrl, "https://gh-proxy.com/${recipe.rootfsUrl}", "https://ghproxy.net/${recipe.rootfsUrl}",
        ), recipe.rootfsUrls)
        assertEquals(51_179_570L, recipe.rootfsArchive(recipe.rootfsUrls.first()).bytes)
        assertEquals(49_770_086L, recipe.rootfsArchive(recipe.rootfsUrl).bytes)
        assertThrows(IllegalArgumentException::class.java) { recipe.rootfsArchive("https://other.example/") }
        assertEquals(3, recipe.nodeUrls.distinct().size)
        assertTrue(recipe.nodeUrls.all { it.endsWith("/v26.15.0/node-v26.15.0-linux-arm64.tar.xz") })
        assertEquals(4, recipe.mirrors.size)
        for ((old, new) in listOf(
            "swr.cn-north-4.myhuaweicloud.com" to "untrusted.example",
            "ddn-k8s/docker.io/debian" to "ddn-k8s/docker.io/other",
            "51179570" to "0",
            "docker.1ms.run" to "other.example",
            "gh-proxy.com" to "other.example", "mirrors.ustc.edu.cn" to "other.example",
            "https://" to "http://", "https://deb." to "http://deb.", "trixie/oci/" to "../",
            "bash" to "--allow-untrusted", "26.15.0" to "24.0.0", "bash" to "npm",
            "glibc" to "musl", "nodejs.org" to "nodejs.org.invalid", "147" to "137",
            "debian13-node26-r1" to "debian13-node26-lab1",
        )) {
            assertTrue(source.contains(old))
            assertThrows(IllegalArgumentException::class.java) { RuntimeRecipe.parse(source.replace(old, new)) }
        }
    }
}
