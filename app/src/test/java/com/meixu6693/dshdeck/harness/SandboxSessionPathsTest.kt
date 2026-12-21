package com.meixu6693.dshdeck.harness

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxSessionPathsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val work by lazy { tmp.newFolder("work").canonicalFile }
    private val repo by lazy { File(work, "dsh-deck").apply { mkdir() } }
    private val docs by lazy { File(repo, "docs").apply { mkdir() } }
    private val other by lazy { File(work, "dsh-deck-other").apply { mkdir() } }

    private fun direct(session: File, cwd: String = session.path, root: String? = session.path) =
        SandboxSessionPaths.resolve(work, null, session.path, root, cwd, true)

    @Test fun secondaryWorkspaceAndNestedSessionUseTheirOwnBoundaries() {
        assertEquals(repo.path, direct(repo).chdir)
        assertEquals(docs, direct(repo, docs.path).cwd)
        assertEquals(docs, direct(docs).root)
        assertEquals(docs.path, direct(docs).mount)
        assertThrows(IllegalArgumentException::class.java) { direct(docs, repo.path) }
    }

    @Test fun staleAndForgedRootsAndWorkdirsNeverFallBackOrCreateAFolder() {
        listOf(work.path, other.path, repo.path + "/missing", repo.path + "/../dsh-deck", "/sdcard", "/workspace",
            repo.path + "/a\u0000b", repo.path + "/.", repo.path + "//docs", "relative",
        ).forEach { path ->
            val error = assertThrows(IllegalArgumentException::class.java) { direct(repo, path) }
            assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("workdir"))
        }
        assertTrue(!File(repo, "missing").exists())
        assertThrows(IllegalArgumentException::class.java) { direct(repo, root = other.path) }
        assertThrows(IllegalArgumentException::class.java) { direct(work) }
    }

    @Test fun symlinksCannotSelectOrReachSiblingWorkspaces() {
        val link = Files.createSymbolicLink(File(repo, "link").toPath(), other.toPath()).toFile()
        File(other, "docs").mkdir()
        assertThrows(IllegalArgumentException::class.java) { direct(link) }
        assertThrows(IllegalArgumentException::class.java) { direct(repo, File(link, "docs").path) }
        assertThrows(IllegalArgumentException::class.java) { direct(repo, link.path) }
    }

    @Test fun legacyGuestAndSingleProjectRemainConfined() {
        assertTrue(docs.isDirectory)
        val guest = SandboxSessionPaths.resolve(work, null, "/workspace/dsh-deck", null, "/workspace/dsh-deck/docs", false)
        assertEquals(repo, guest.root)
        assertEquals("/workspace/dsh-deck/docs", guest.chdir)
        assertEquals(repo, SandboxSessionPaths.resolve(work, repo, "/workspace", null, "/workspace/docs", false).root)
        assertThrows(IllegalArgumentException::class.java) {
            SandboxSessionPaths.resolve(work, repo, other.path, null, other.path, true)
        }
    }
}
