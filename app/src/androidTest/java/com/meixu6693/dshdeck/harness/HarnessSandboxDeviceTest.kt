package com.meixu6693.dshdeck.harness

import android.content.ContentUris
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SandboxSmokeTest
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** End-to-end from the host protocol through the packaged runner in an app UID.
 * Uses a dedicated fixture, never the user's runtime, login or work directories. */
class HarnessSandboxDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val session = "fixture-" + UUID.randomUUID().toString()
    private val key = UUID.randomUUID().toString()
    private val socket = File(context.cacheDir, "sb-${session.takeLast(10)}.sock")
    private lateinit var root: File
    private lateinit var dirs: SandboxDirs
    private lateinit var cwd: File
    private var server: HarnessBashSandbox? = null
    @Volatile private var network = false

    @Before fun start() {
        check(context.packageName.endsWith(".dev"))
        dirs = SandboxSmokeTest.prepareTestSandbox()
        val app = AndroidSandbox(dirs, { SandboxStatus.Ready(network) }, { AndroidSandbox.dns(context) })
        dirs.work.mkdirs()
        root = Files.createTempDirectory(dirs.work.toPath(), "dsh-deck-").toFile().canonicalFile
        cwd = root
        File(root, "docs").mkdir()
        server = HarnessBashSandbox(context, app, { if (it == session) cwd.path else null }, socket, null, key).also { it.start() }
    }

    @After fun end() {
        server?.close()
        if (::root.isInitialized) RootfsExtractor.deleteTree(root)
        if (::dirs.isInitialized) RootfsExtractor.deleteTree(dirs.gh)
    }

    private data class Result(val code: Int, val text: String)
    private fun run(
        command: String = "echo hi", mode: String = "workspace-write", dir: File = cwd,
        approved: String? = null, content: String? = null, pty: Boolean = false,
        env: Map<String, String> = emptyMap(), auth: String = key, login: Boolean = false,
    ): Result = LocalSocket().use { client ->
        client.connect(LocalSocketAddress(socket.path, LocalSocketAddress.Namespace.FILESYSTEM))
        client.soTimeout = 45_000
        val input = DataInputStream(client.inputStream)
        val out = DataOutputStream(client.outputStream)
        val request = JSONObject().put("v", 1).put("key", auth).put("sessionId", session).put("root", cwd.path)
            .put("mode", mode).put("cwd", dir.path).put("env", JSONObject(env)).put("approvedTarget", approved)
        when {
            content != null -> request.put("op", "download").put("size", content.toByteArray().size)
            pty -> request.put("argv", JSONArray(listOf("/bin/bash", "--noprofile", "--norc", "-i"))).put("cols", 97).put("rows", 35)
            else -> request.put("argv", JSONArray(listOf("bash", "-c", command)))
        }
        out.write("$request\n".toByteArray())
        out.flush()
        fun send(type: Char, payload: ByteArray) {
            out.write(type.code)
            out.writeInt(payload.size)
            out.write(payload)
            out.flush()
        }
        val text = StringBuilder()
        var result: Result? = null
        var sent = false
        while (result == null) {
            val type = input.readUnsignedByte().toChar()
            val length = input.readInt()
            require(length in 0..1_048_576)
            if (type == 'X') {
                require(length == 4)
                result = Result(input.readInt(), text.toString())
                break
            }
            val bytes = ByteArray(length).also(input::readFully)
            when (type) {
                'F' -> result = Result(125, bytes.decodeToString())
                'R' -> if (pty) {
                    assertTrue("Missing PTY process ID", bytes.decodeToString().toInt() > 1)
                    send('W', java.nio.ByteBuffer.allocate(8).putInt(86).putInt(33).array())
                } else {
                    if (content != null) send('I', content.toByteArray())
                    send('C', ByteArray(0))
                }
                'O', 'D' -> {
                    text.append(bytes.decodeToString())
                    if (pty && !sent && text.contains("dsh> ")) {
                        sent = true
                        send('I', (if (login) "$command\n" else "$command\nexit\n").toByteArray())
                    }
                    if (login && ("GitHub.com" in text || "Where do you use GitHub" in text)) {
                        // Stop before selecting an account or initiating a device login.
                        send('T', ByteArray(0))
                        result = Result(0, text.toString())
                    }
                }
            }
        }
        checkNotNull(result)
    }

    @Test fun secondaryWorkspaceAndSubdirectory() {
        val ready = checkNotNull(server).status()
        assertTrue(ready.detail, ready.ready && ready.listening && "partial" in ready.detail)
        for (directory in listOf(root, File(root, "docs"))) {
            cwd = directory
            val r = run("pwd; echo hi")
            assertEquals(r.text, 0, r.code)
            assertEquals("${directory.path}\nhi", r.text.trim())
        }
        val outside = run(dir = root)
        assertEquals(outside.text, 125, outside.code)
        assertTrue(outside.text, outside.text.contains(root.path))
    }

    @Test fun enforcedReadOnlyAndNoShadowWrites() {
        val rw = run("echo ok > f && git init -q && ln -s f copy && cat copy")
        assertEquals(rw.text, 0, rw.code)
        assertEquals("ok", rw.text.trim())
        assertFalse(File(root, ".l2s").exists())
        val ro = run("echo bad > f; echo hi > /tmp/test", "read-only")
        assertNotEquals(ro.text, 0, ro.code)
        assertEquals("ok", File(root, "f").readText().trim())
        val shadow = run("git clone . /sdcard/x")
        assertNotEquals(shadow.text, 0, shadow.code)
        assertFalse(File(SandboxSmokeTest.testDirs.rootfs, "sdcard/x").exists())
        assertEquals(125, run(auth = "bogus").code)
        assertEquals(125, run(env = mapOf("DSH_API_KEY" to "test-value")).code)
        val env = run("test -n \"\$GH_TOKEN\" && test -z \"\$DECK_ANDROID_SANDBOX_KEY\"", env = mapOf("GH_TOKEN" to "fixture"))
        assertEquals(env.text, 0, env.code)
    }

    @Test fun interactiveBash() {
        val r = run("pwd; sleep 0.35; stty size; git --version; gh --version; gh auth login --help | head -2; test -t 0 && echo PTY-ready", pty = true)
        assertEquals(r.text, 0, r.code)
        for (item in listOf("33 86", "git version ", "gh version ", cwd.path, "PTY-ready", "]133;D;")) {
            assertTrue("$item missing\n${r.text}", r.text.contains(item))
        }
    }

    @Test fun ghLoginReachesInteractivePrompt() {
        val r = run("gh auth login", pty = true, login = true)
        assertTrue(r.text, "GitHub.com" in r.text || "Where do you use GitHub" in r.text)
    }

    @Test fun approvedInstallInTestRootfs() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("networkTests") == "true")
        network = true
        val result = run("apk add curl tree pv", "danger-full-access", approved = "/sbin/apk")
        assertEquals(result.text, 0, result.code)
        val later = run("curl --version && tree --version && pv --version")
        assertEquals(later.text, 0, later.code)
        assertTrue(later.text, "curl " in later.text && "tree v" in later.text && "pv " in later.text)
        assertEquals(125, run("apk add curl").code)
    }

    @Test fun additionalDirectoryIsGrantedOnce() {
        val other = Files.createTempDirectory(root.parentFile!!.toPath(), "other-").toFile()
        try {
            val cmd = "echo ok > '${other.path}/out'"
            assertNotEquals(0, run(cmd).code)
            val ok = run(cmd, "danger-full-access", approved = other.path)
            assertEquals(ok.text, 0, ok.code)
            assertEquals("ok", File(other, "out").readText().trim())
            assertNotEquals(0, run(cmd).code)
            assertEquals(125, run(cmd, "danger-full-access", approved = "/data").code)
        } finally {
            RootfsExtractor.deleteTree(other)
        }
    }

    @Test fun downloadsViaMediaStore() {
        val resolver = context.contentResolver
        val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        for (bash in listOf(true, false)) {
            val name = "Deck-fixture-${UUID.randomUUID()}.txt"
            val path = "/sdcard/Download/$name"
            val cmd = "printf 'hello' > '$path'"
            fun item() = resolver.query(downloads, arrayOf("_id"), "_display_name=?", arrayOf(name), null)!!.use {
                if (it.moveToFirst()) ContentUris.withAppendedId(downloads, it.getLong(0)) else null
            }
            assertNull(item())
            try {
                assertNotEquals(0, run(cmd).code)
                assertNull(item())
                val r = run(cmd, "danger-full-access", approved = path, content = if (bash) null else "hello")
                assertEquals(r.text, 0, r.code)
                assertTrue(r.text, r.text.contains(path))
                assertEquals("hello", resolver.openInputStream(checkNotNull(item()))!!.bufferedReader().use { it.readText() })
                assertNotEquals(0, run(cmd).code)
            } finally {
                item()?.let { resolver.delete(it, null, null) }
            }
        }
    }

    @Test fun offlineAndPackageGuard() {
        val result = run("node -e 'const s=require(\"net\").connect(443,\"1.1.1.1\");s.on(\"error\",e=>console.log(e.code))'")
        assertTrue(result.text, "EACCES" in result.text || "EPERM" in result.text)
        assertEquals(125, run("apk add curl").code)
        assertEquals(125, run("apk add curl", "danger-full-access", approved = "/sbin/apk").code)
    }
}
