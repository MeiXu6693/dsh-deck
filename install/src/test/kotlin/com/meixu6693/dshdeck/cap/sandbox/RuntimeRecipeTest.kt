package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.*
import org.junit.Test

class RuntimeRecipeTest {
    @Test fun shipsOnlyHttpsRepositoriesAndPackageArguments() {
        val source = java.io.File("../app/src/main/assets/appine/MANIFEST.json").readText()
        val recipe = RuntimeRecipe.parse(source)
        assertTrue("nodejs~26" in recipe.packages)
        assertTrue("bubblewrap" in recipe.packages)
        assertTrue(recipe.path.endsWith("aarch64.tar.gz"))
        for ((old, new) in listOf("https://" to "http://", "releases/" to "../",
            "bash" to "--allow-untrusted", "nodejs~26" to "nodejs~24", "bash" to "npm")) {
            assertThrows(IllegalArgumentException::class.java) { RuntimeRecipe.parse(source.replace(old, new)) }
        }
    }
}
