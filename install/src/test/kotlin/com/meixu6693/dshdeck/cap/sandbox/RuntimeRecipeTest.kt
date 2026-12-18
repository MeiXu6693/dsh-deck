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
        assertEquals(3, recipe.rootfsUrls.distinct().size)
        assertTrue(recipe.rootfsUrls.all { it.endsWith(recipe.rootfsUrl) })
        assertEquals(3, recipe.nodeUrls.distinct().size)
        assertTrue(recipe.nodeUrls.all { it.endsWith("/v26.15.0/node-v26.15.0-linux-arm64.tar.xz") })
        assertEquals(4, recipe.mirrors.size)
        for ((old, new) in listOf(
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
