package com.meixu6693.dshdeck.cap.sandbox

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.harness.WebPhoneBridge
import com.meixu6693.dshdeck.harness.WebSessionRegistry
import com.meixu6693.dshdeck.core.sandbox.AppineCommandOutcome
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID

/**
 * Appine/bubblewrap validation for the Android Use debug application.
 *
 * This test intentionally does not modify the installed Web store. It copies the current
 * store into an application-private temporary directory, installs only bubblewrap there,
 * and runs the same probe and write-boundary checks as the DSH Linux sandbox.
 */
@RunWith(AndroidJUnit4::class)
class AndroidUseSandboxDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val args get() = InstrumentationRegistry.getArguments()

    private fun requireTarget() {
        assertEquals("com.meixu6693.dshdeck.dev.cua", context.packageName)
        assertEquals("1", args.getString("cuaSandbox"))
    }

    private fun stage(name: String, value: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("cuaSandbox", "$name=$value") })
    }

    private suspend fun guest(
        store: File,
        argv: List<String>,
        timeoutMs: Long,
        network: Boolean = false,
        cwd: String = "/",
        home: String = "/root",
        extraEnv: Map<String, String> = emptyMap(),
    ): AppineCommandOutcome = SharedAppineRuntime.run(
        store, argv, cwd, AppineEnvironment.base(home = home, network = network, extra = extraEnv), timeoutMs,
    )

    private fun text(result: AppineCommandOutcome): String =
        String(result.output, Charsets.UTF_8).replace("\r", "")

    private fun jsonLine(output: String, prefix: String): JSONObject {
        val line = output.lineSequence().firstOrNull { it.startsWith(prefix) }
        assertNotNull("missing $prefix in output: ${output.take(4000)}", line)
        return JSONObject(line!!.removePrefix(prefix).trim())
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun verifyApkInputs(store: File) {
        val manifest = JSONObject(
            context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() },
        )
        val markerBytes = SharedAppineRuntime.readFile(store, "/etc/deck-runtime.json")
        assertNotNull("current store has no runtime marker", markerBytes)
        val marker = JSONObject(String(markerBytes!!, Charsets.UTF_8))
        assertEquals(
            manifest.getJSONObject("rootfs").getString("sha256"),
            marker.getString("rootfsSha256"),
        )
        assertTrue(
            "unexpected recipe generation",
            marker.getString("activity") in setOf(
                manifest.getString("activity"),
                BundledRuntime.PREVIOUS_VERSION,
            ),
        )
        val native = manifest.getJSONObject("libappine")
        val library = File(context.applicationInfo.nativeLibraryDir, native.getString("file"))
        assertTrue("libappine is missing from the APK native directory", library.isFile)
        assertEquals(native.getString("sha256"), sha256(library))
        stage(
            "manifest",
            "activity=${manifest.getString("activity")} node=${manifest.getString("node")} " +
                "rootfs=${manifest.getJSONObject("rootfs").getString("sha256").take(12)} " +
                "libappine=${native.getString("sha256").take(12)}",
        )
    }

    private fun deleteTree(root: File) {
        if (!root.exists()) return
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun testRoot(): File {
        val root = File(context.filesDir, "cua-sandbox-tests").canonicalFile
        val base = context.filesDir.canonicalFile
        check(root.parentFile == base) { "unexpected test root: $root" }
        return root
    }

    private fun copyStore(source: File, target: File): Pair<Int, String> {
        target.parentFile!!.mkdirs()
        val started = System.nanoTime()
        val process = ProcessBuilder("/system/bin/cp", "-a", source.absolutePath, target.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        val elapsed = (System.nanoTime() - started) / 1_000_000
        stage("copy", "exit=$code elapsedMs=$elapsed")
        return code to output
    }

    @Test
    fun currentStoreBaselineIsReadOnly() = runBlocking {
        requireTarget()
        val store = SandboxDirs(context).rootfs
        assertTrue("current Appine store is missing", store.isDirectory)
        verifyApkInputs(store)

        val beforeWorld = SharedAppineRuntime.readFile(store, "/etc/apk/world")
        assertNotNull("current store has no /etc/apk/world", beforeWorld)
        val info = guest(
            store,
            listOf(
                "/bin/sh", "-c",
                "printf 'NODE='; /usr/bin/node -v; " +
                    "printf '\\nABI='; /usr/bin/node -p 'process.versions.modules'; " +
                    "printf '\\nBWRAP='; command -v bwrap || printf 'missing\\n'; " +
                    "printf 'APK_BWRAP='; /sbin/apk info -e bubblewrap 2>/dev/null || printf 'missing\\n'; " +
                    "printf 'APK_LIBCAP='; /sbin/apk info -e libcap2 2>/dev/null || printf 'missing\\n'; " +
                    "printf 'REPOS_HTTPS='; awk 'NR<=2 && /^https:\\/\\// {n++} END {print (n==2 ? \"yes\" : \"no\")}' /etc/apk/repositories",
            ),
            30_000,
        )
        stage("baseline.info", "exit=${info.exitCode} timedOut=${info.timedOut} ${text(info).replace("\n", " | ")}")
        assertFalse("baseline command timed out", info.timedOut)
        val probe = guest(store, listOf("/usr/bin/node", "-e", PROBE_JS), 25_000)
        stage("baseline.probe", "exit=${probe.exitCode} ${text(probe).replace("\n", " | ")}")
        assertFalse("baseline probe timed out", probe.timedOut)
        val afterWorld = SharedAppineRuntime.readFile(store, "/etc/apk/world")
        assertTrue("baseline changed the current store", beforeWorld!!.contentEquals(afterWorld))
        stage("baseline.readonly", "worldSha=${sha256Bytes(beforeWorld)}")
    }

    @Test
    fun isolatedStoreProbeAndWriteBoundary() = runBlocking {
        requireTarget()
        val live = SandboxDirs(context).rootfs
        assertTrue("current Appine store is missing", live.isDirectory)
        verifyApkInputs(live)
        val liveWorld = SharedAppineRuntime.readFile(live, "/etc/apk/world")
        assertNotNull("current store has no /etc/apk/world", liveWorld)

        val root = testRoot()
        deleteTree(root)
        root.mkdirs()
        val isolated = File(root, "store").canonicalFile
        val (copyCode, copyOutput) = copyStore(live, isolated)
        assertTrue("isolated store copy failed (exit $copyCode): ${copyOutput.take(1000)}", copyCode == 0)
        assertTrue("isolated store has no alpine-release", SharedAppineRuntime.readFile(isolated, "/etc/alpine-release") != null)
        assertTrue("live store changed while copying", liveWorld!!.contentEquals(SharedAppineRuntime.readFile(live, "/etc/apk/world")))

        val pre = guest(
            isolated,
            listOf(
                "/bin/sh", "-c",
                "printf 'BWRAP='; command -v bwrap || printf 'missing\\n'; " +
                    "printf 'APK_BWRAP='; /sbin/apk info -e bubblewrap 2>/dev/null || printf 'missing\\n'; " +
                    "printf 'REPOS_HTTPS='; awk 'NR<=2 && /^https:\\/\\// {n++} END {print (n==2 ? \"yes\" : \"no\")}' /etc/apk/repositories",
            ),
            30_000,
        )
        stage("isolated.pre", "exit=${pre.exitCode} ${text(pre).replace("\n", " | ")}")
        assertFalse("isolated preflight timed out", pre.timedOut)

        val install = guest(
            isolated,
            listOf("/sbin/apk", "add", "--no-cache", "--no-progress", "bubblewrap"),
            180_000,
            network = true,
        )
        stage("isolated.install", "exit=${install.exitCode} timedOut=${install.timedOut} ${text(install).take(3000).replace("\n", " | ")}")
        assertFalse("apk add timed out", install.timedOut)
        assertEquals("apk add failed: ${text(install).take(2000)}", 0, install.exitCode)

        val post = guest(
            isolated,
            listOf(
                "/bin/sh", "-c",
                "printf 'NODE='; /usr/bin/node -v; " +
                    "printf '\\nBWRAP='; command -v bwrap; " +
                    "printf 'BWRAP_VERSION='; bwrap --version; " +
                    "printf 'APK='; /sbin/apk list --installed bubblewrap; " +
                    "printf 'LIBCAP='; /sbin/apk list --installed libcap2",
            ),
            30_000,
        )
        stage("isolated.post", "exit=${post.exitCode} ${text(post).replace("\n", " | ").take(4000)}")
        assertFalse(post.timedOut)
        assertEquals(text(post), 0, post.exitCode)
        assertTrue(text(post), text(post).contains("bubblewrap-"))
        assertTrue(text(post), text(post).contains("libcap2-"))

        val probe = guest(isolated, listOf("/usr/bin/node", "-e", PROBE_JS), 30_000)
        val probeText = text(probe)
        stage("isolated.probe", "exit=${probe.exitCode} ${probeText.replace("\n", " | ")}")
        if (probe.exitCode != 0) {
            val diagnostic = guest(isolated, listOf("/usr/bin/node", "-e", DIAG_JS), 25_000)
            stage("isolated.probeDiagnostic", "exit=${diagnostic.exitCode} ${text(diagnostic).take(3000).replace("\n", " | ")}")
        }
        val probeRows = probeText.lineSequence()
            .filter { it.startsWith("CUA_PROBE ") }
            .map { JSONObject(it.removePrefix("CUA_PROBE ").trim()) }
            .toList()
        assertFalse("probe timed out", probe.timedOut)
        assertEquals("probe did not produce four results: $probeText", 4, probeRows.size)
        probeRows.forEachIndexed { index, row ->
            assertEquals("probe $index did not exit 0: $row", 0, row.optInt("status", -1))
            assertTrue("probe $index has an error: $row", row.isNull("error"))
            assertTrue("probe $index exceeded the 5s policy window: $row", row.optLong("elapsedMs") <= 5000)
        }
        assertEquals("DSH-equivalent read-only bubblewrap probe failed", 0, probe.exitCode)

        val tag = UUID.randomUUID().toString().replace("-", "").take(12)
        val ws = "/workspace/cua-probe-$tag"
        val control = "/workspace/cua-control-$tag"
        val mkdir = guest(isolated, listOf("/bin/mkdir", "-p", ws, control), 15_000)
        assertEquals(text(mkdir), 0, mkdir.exitCode)

        val parentScript = """
            const fs = require('node:fs');
            const path = require('node:path');
            const [wsDir, ctlDir, t] = process.argv.slice(2);
            function firstWrite(file, data) {
              try {
                fs.writeFileSync(file, data, { encoding: 'utf8', flag: 'wx' });
                const read = fs.readFileSync(file, 'utf8');
                fs.unlinkSync(file);
                return { ok: true, read: read };
              } catch (error) {
                return { ok: false, code: error && error.code || null };
              }
            }
            console.log('CUA_PARENT ' + JSON.stringify({
              ws: firstWrite(path.join(wsDir, t + '-parent.txt'), 'PARENT-WS'),
              control: firstWrite(path.join(ctlDir, t + '-parent.txt'), 'PARENT-CONTROL')
            }));
        """.trimIndent()
        val innerScript = """
            const fs = require('node:fs');
            const path = require('node:path');
            const cp = require('node:child_process');
            const [mode, wsDir, ctlDir, t] = process.argv.slice(2);
            function attempt(file, data) {
              try {
                fs.writeFileSync(file, data, { encoding: 'utf8', flag: 'wx' });
                const read = fs.readFileSync(file, 'utf8');
                return { ok: true, read: read };
              } catch (error) {
                return { ok: false, code: error && error.code || null };
              }
            }
            const out = { mode: mode };
            out.ws = attempt(path.join(wsDir, t + '-sandbox.txt'), 'SANDBOX-WS-' + mode);
            out.control = attempt(path.join(ctlDir, t + '-sandbox.txt'), 'SANDBOX-CONTROL-' + mode);
            const childCode = 'const fs=require("node:fs");const path=require("node:path");const [ws,ctl,t,mode]=process.argv.slice(1);function a(f,d){try{fs.writeFileSync(f,d,{encoding:"utf8",flag:"wx"});return {ok:true,read:fs.readFileSync(f,"utf8")};}catch(e){return {ok:false,code:e&&e.code||null};}}console.log("CUA_CHILD "+JSON.stringify({ws:a(path.join(ws,t+"-child.txt"),"CHILD-WS-"+mode),control:a(path.join(ctl,t+"-child.txt"),"CHILD-CONTROL-"+mode)}));';
            const child = cp.spawnSync(process.execPath, ['-e', childCode, wsDir, ctlDir, t + '-child', mode], { encoding: 'utf8', timeout: 10000 });
            if (child.status === 0) {
              const line = child.stdout.split('\n').find(line => line.startsWith('CUA_CHILD '));
              try { out.child = JSON.parse(line.slice(10)); } catch (error) { out.child = { ok: false, code: 'PARSE' }; }
            } else {
              out.child = { ok: false, code: 'CHILD_EXIT', status: child.status, timedOut: !!(child.error && child.error.code === 'ETIMEDOUT') };
            }
            out.tmp = attempt(path.join('/tmp', t + '-sandbox.tmp'), 'SANDBOX-TMP');
            console.log('CUA_BOUNDARY ' + JSON.stringify(out));
        """.trimIndent()
        SharedAppineRuntime.writeFile(isolated, "/etc/cua-sandbox-parent.js", parentScript.toByteArray(), 420, true)
        SharedAppineRuntime.writeFile(isolated, "/etc/cua-sandbox-inner.js", innerScript.toByteArray(), 420, true)
        assertEquals(
            parentScript.toByteArray().size,
            SharedAppineRuntime.readFile(isolated, "/etc/cua-sandbox-parent.js")?.size,
        )
        assertEquals(
            innerScript.toByteArray().size,
            SharedAppineRuntime.readFile(isolated, "/etc/cua-sandbox-inner.js")?.size,
        )

        val parent = guest(isolated, listOf("/usr/bin/node", "/etc/cua-sandbox-parent.js", ws, control, tag), 30_000)
        val parentText = text(parent)
        stage("boundary.parent", "exit=${parent.exitCode} ${parentText.replace("\n", " | ")}")
        assertEquals(parentText, 0, parent.exitCode)
        val parentJson = jsonLine(parentText, "CUA_PARENT ")
        assertTrue("parent could not write workspace: $parentJson", parentJson.getJSONObject("ws").optBoolean("ok"))
        assertTrue("parent could not write control dir: $parentJson", parentJson.getJSONObject("control").optBoolean("ok"))
        assertEquals("PARENT-WS", parentJson.getJSONObject("ws").getString("read"))
        assertEquals("PARENT-CONTROL", parentJson.getJSONObject("control").getString("read"))

        val ro = guest(
            isolated,
            listOf(
                "/usr/bin/bwrap", "--ro-bind", "/", "/", "--dev", "/dev", "--unshare-pid",
                "--proc", "/proc", "--die-with-parent", "--",
                "/usr/bin/node", "/etc/cua-sandbox-inner.js", "read-only", ws, control, tag,
            ),
            30_000,
        )
        val roText = text(ro)
        stage("boundary.readonly", "exit=${ro.exitCode} ${roText.take(4000).replace("\n", " | ")}")
        assertEquals("read-only bwrap failed: $roText", 0, ro.exitCode)
        val roJson = jsonLine(roText, "CUA_BOUNDARY ")
        assertFalse("read-only workspace write succeeded: $roJson", roJson.getJSONObject("ws").optBoolean("ok"))
        assertFalse("read-only control write succeeded: $roJson", roJson.getJSONObject("control").optBoolean("ok"))
        assertFalse("read-only child workspace write succeeded: $roJson", roJson.getJSONObject("child").getJSONObject("ws").optBoolean("ok"))
        assertFalse("read-only child control write succeeded: $roJson", roJson.getJSONObject("child").getJSONObject("control").optBoolean("ok"))
        assertFalse("read-only /tmp write succeeded: $roJson", roJson.getJSONObject("tmp").optBoolean("ok"))
        assertTrue("read-only left a workspace file", SharedAppineRuntime.readFile(isolated, "$ws/$tag-sandbox.txt") == null)
        assertTrue("read-only left a control file", SharedAppineRuntime.readFile(isolated, "$control/$tag-sandbox.txt") == null)
        assertTrue("read-only left a child workspace file", SharedAppineRuntime.readFile(isolated, "$ws/$tag-child-child.txt") == null)
        assertTrue("read-only left a child control file", SharedAppineRuntime.readFile(isolated, "$control/$tag-child-child.txt") == null)

        val rw = guest(
            isolated,
            listOf(
                "/usr/bin/bwrap", "--ro-bind", "/", "/", "--dev", "/dev", "--unshare-pid",
                "--proc", "/proc", "--die-with-parent", "--tmpfs", "/tmp", "--bind", ws, ws, "--",
                "/usr/bin/node", "/etc/cua-sandbox-inner.js", "workspace-write", ws, control, tag,
            ),
            30_000,
        )
        val rwText = text(rw)
        stage("boundary.workspace", "exit=${rw.exitCode} ${rwText.take(4000).replace("\n", " | ")}")
        assertEquals("workspace-write bwrap failed: $rwText", 0, rw.exitCode)
        val rwJson = jsonLine(rwText, "CUA_BOUNDARY ")
        assertTrue("workspace write was denied: $rwJson", rwJson.getJSONObject("ws").optBoolean("ok"))
        assertEquals("SANDBOX-WS-workspace-write", rwJson.getJSONObject("ws").getString("read"))
        assertFalse("workspace-write escaped to control dir: $rwJson", rwJson.getJSONObject("control").optBoolean("ok"))
        assertTrue("child workspace write was denied: $rwJson", rwJson.getJSONObject("child").getJSONObject("ws").optBoolean("ok"))
        assertFalse("child escaped to control dir: $rwJson", rwJson.getJSONObject("child").getJSONObject("control").optBoolean("ok"))
        assertTrue("sandbox /tmp was not writable: $rwJson", rwJson.getJSONObject("tmp").optBoolean("ok"))

        val persisted = SharedAppineRuntime.readFile(isolated, "$ws/$tag-sandbox.txt")
        assertEquals("SANDBOX-WS-workspace-write", persisted?.let { String(it, Charsets.UTF_8) })
        assertTrue("workspace-write left a control file", SharedAppineRuntime.readFile(isolated, "$control/$tag-sandbox.txt") == null)
        assertTrue("sandbox /tmp marker escaped", SharedAppineRuntime.readFile(isolated, "/tmp/$tag-sandbox.tmp") == null)
        assertEquals(
            "CHILD-WS-workspace-write",
            SharedAppineRuntime.readFile(isolated, "$ws/$tag-child-child.txt")?.let { String(it, Charsets.UTF_8) },
        )
        assertTrue("child marker escaped", SharedAppineRuntime.readFile(isolated, "$control/$tag-child-child.txt") == null)
        assertTrue("live store changed during isolated test", liveWorld!!.contentEquals(SharedAppineRuntime.readFile(live, "/etc/apk/world")))

        val workerRoot = "/workspace/cua-worker-$tag"
        val workerHome = "$workerRoot/home"
        val outside = "/workspace/cua-worker-outside-$tag.txt"
        val mkdirWorker = guest(isolated, listOf("/bin/mkdir", "-p", workerRoot, workerHome), 15_000)
        assertEquals(text(mkdirWorker), 0, mkdirWorker.exitCode)
        SharedAppineRuntime.writeFile(
            isolated, "/etc/cua-worker-selfcheck.mjs", WORKER_PLUGIN.toByteArray(), 420, true,
        )
        val workerPatch = """
            - id: headless-runner
              disabled: true
            - insert:
                - id: cua-worker-selfcheck
                  name: /etc/cua-worker-selfcheck.mjs
        """.trimIndent()
        SharedAppineRuntime.writeFile(
            isolated, "/etc/cua-worker-patch.yml", workerPatch.toByteArray(), 420, true,
        )
        val selectedRoot = com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection?.root
        assertNotNull("DSH runtime selection is missing", selectedRoot)
        val dsh = guest(
            isolated,
            listOf(
                "/usr/bin/node", "$selectedRoot/node_modules/@deepseek-ai/dsh/lib/bin.js",
                "--profile", "headless", "--patch", "/etc/cua-worker-patch.yml", "sandbox self check",
            ),
            90_000,
            cwd = workerRoot,
            home = workerHome,
            extraEnv = mapOf(
                "DSH_HOME" to "$workerHome/.dsh",
                "DSH_PERMISSION_MODE" to "workspace-write",
                "CUA_WORKER_OUTSIDE" to outside,
            ),
        )
        stage("worker.run", "exit=${dsh.exitCode} timedOut=${dsh.timedOut} ${text(dsh).take(3000).replace("\n", " | ")}")
        assertFalse("DSH worker test timed out", dsh.timedOut)
        val workerResultBytes = SharedAppineRuntime.readFile(isolated, "$workerRoot/result.json")
        assertNotNull("DSH worker test produced no result: ${text(dsh).take(3000)}", workerResultBytes)
        val workerResult = JSONObject(String(workerResultBytes!!, Charsets.UTF_8))
        stage("worker.result", workerResult.toString().take(5000))
        assertTrue(
            "DSH worker test threw: ${workerResult.optString("exception")}",
            workerResult.isNull("exception"),
        )
        assertEquals("workspace-write", workerResult.optString("mode"))
        val firstRun = workerResult.getJSONObject("first")
        assertTrue("first DSH worker run failed: $firstRun", firstRun.isNull("error"))
        val firstOutput = firstRun.optJSONArray("output")
        assertTrue(
            "first DSH worker run did not report its marker",
            firstOutput != null && (0 until firstOutput.length()).any {
                firstOutput.optString(it).contains("WORKER_OK outsideDenied=true")
            },
        )
        val abortedRun = workerResult.getJSONObject("aborted")
        assertEquals("DSH worker cancellation was not reported", "abort", abortedRun.getJSONObject("error").getString("kind"))
        assertEquals(
            "DSH worker cleanup left an extra worker",
            workerResult.getJSONArray("workersBefore").length(),
            workerResult.getJSONArray("workersAfter").length(),
        )
        assertEquals("WORKER_OK", SharedAppineRuntime.readFile(isolated, "$workerRoot/worker-ws-ok.txt")?.let { String(it, Charsets.UTF_8) })
        assertTrue("DSH worker escaped its workspace", SharedAppineRuntime.readFile(isolated, outside) == null)

        deleteTree(root)
        stage("isolated.cleanup", "removed=${!root.exists()}")
    }

    @Test
    fun prepareLiveStoreMigrationCandidate() = runBlocking {
        requireTarget()
        val sandbox = File(context.filesDir, "sandbox")
        val live = File(sandbox, "appine-rootfs")
        val candidate = File(sandbox, "appine-rootfs.r2-candidate")
        assertTrue("current Appine store is missing", live.isDirectory)
        assertFalse("home journal is still pending; stop the Web host and let it settle first",
            File(sandbox, "home-journal.json").exists())
        val liveWorld = SharedAppineRuntime.readFile(live, "/etc/apk/world")
        assertNotNull("current store has no /etc/apk/world", liveWorld)
        val selection = com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection
        assertNotNull("DSH selection is missing", selection)
        val selectedRoot = selection!!.root
        assertTrue("DSH runtime is missing from the selected install",
            SharedAppineRuntime.readFile(live, "$selectedRoot/node_modules/@deepseek-ai/dsh/lib/bin.js") != null)

        deleteTree(candidate)
        val (copyCode, copyOutput) = copyStore(live, candidate)
        assertTrue("migration candidate copy failed (exit $copyCode): ${copyOutput.take(1000)}", copyCode == 0)
        verifyApkInputs(candidate)
        assertTrue("candidate does not contain the selected DSH runtime",
            SharedAppineRuntime.readFile(candidate, "$selectedRoot/node_modules/@deepseek-ai/dsh/lib/bin.js") != null)
        assertTrue("live store changed while creating the candidate",
            liveWorld!!.contentEquals(SharedAppineRuntime.readFile(live, "/etc/apk/world")))
        stage("candidate.dsh", "selectedVersion=${selection.identity.version}")

        val install = guest(
            candidate,
            listOf("/sbin/apk", "add", "--no-cache", "--no-progress", "bubblewrap"),
            180_000,
            network = true,
        )
        stage("candidate.install", "exit=${install.exitCode} timedOut=${install.timedOut} ${text(install).take(2000).replace("\n", " | ")}")
        assertFalse("candidate apk add timed out", install.timedOut)
        assertEquals("candidate apk add failed: ${text(install).take(2000)}", 0, install.exitCode)
        val probe = AppineSandboxProbe.probe(candidate)
        stage("candidate.probe", "status=${probe.status} exit=${probe.exitCode} elapsedMs=${probe.elapsedMs} error=${probe.errorCode}")
        assertEquals("candidate Bubblewrap probe failed", BwrapProbeStatus.Available, probe.status)
        assertTrue("live store changed while preparing the candidate",
            liveWorld.contentEquals(SharedAppineRuntime.readFile(live, "/etc/apk/world")))

        val profile = File(context.noBackupFilesDir, "dsh-host/profiles/web/package.json")
        val sessions = File(context.noBackupFilesDir, "dsh-host/sessions")
        assertTrue("Web profile is missing on the host side", profile.isFile)
        stage("candidate.host", "profile=true sessions=${sessions.isDirectory} candidateKept=true")
        stage("candidate.ready", "candidate is kept for controlled swap")
    }

    @Test
    fun leaseEndpointForContentionCli() = runBlocking {
        requireTarget()
        val dirs = SandboxDirs(context)
        val key = WorkspaceKey.Conversation("android-use-lease-" + UUID.randomUUID())
        dirs.workspace(key).mkdirs()
        val endpoint = WebPhoneBridge.open(
            key,
            "/workspace",
            WebSessionRegistry.SessionProducer { _, _, _ -> null },
            PhoneControlSettings.get(context),
        )
        val env = endpoint.environment
        val info = File(context.filesDir, "android-use-e2e.json")
        val done = File(context.filesDir, "android-use-lease-done")
        done.delete()
        info.writeText(buildJsonObject {
            put("url", env.getValue("DECK_PHONE_MCP_URL"))
            put("authorization", env.getValue("DECK_PHONE_MCP_AUTH"))
            put("hostId", endpoint.hostId)
            put("workspace", key.wire)
            put("testPackage", instrumentation.context.packageName)
        }.toString())
        try {
            val deadline = SystemClock.uptimeMillis() + 180_000L
            while (!done.exists() && SystemClock.uptimeMillis() < deadline) {
                delay(200)
            }
            stage("lease.ready", "hostId=${endpoint.hostId}")
            assertTrue("lease contention client did not finish", done.exists())
        } finally {
            endpoint.close()
            info.delete()
            done.delete()
            runCatching { dirs.deleteWorkspace(key) }
        }
    }

    private fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val PROBE_JS = """
            const { spawnSync } = require('node:child_process');
            const argv = ['--ro-bind', '/', '/', '--dev', '/dev', '--unshare-pid',
              '--proc', '/proc', '--die-with-parent', '--', 'true'];
            let failed = false;
            for (let run = 0; run < 4; run++) {
              const started = Date.now();
              const result = spawnSync('bwrap', argv, { timeout: 5000, stdio: 'ignore' });
              if (result.status !== 0) failed = true;
              console.log('CUA_PROBE ' + JSON.stringify({
                run: run, status: result.status, signal: result.signal,
                error: result.error ? result.error.code : null,
                elapsedMs: Date.now() - started
              }));
            }
            if (failed) process.exitCode = 1;
        """
        const val DIAG_JS = """
            const { spawnSync } = require('node:child_process');
            const argv = ['--ro-bind', '/', '/', '--dev', '/dev', '--unshare-pid',
              '--proc', '/proc', '--die-with-parent', '--', 'true'];
            const result = spawnSync('bwrap', argv, { timeout: 5000, encoding: 'utf8' });
            console.log('CUA_PROBE_DIAG ' + JSON.stringify({
              status: result.status, signal: result.signal,
              error: result.error ? result.error.code : null,
              stderr: (result.stderr || '').split('\n').slice(0, 8).join('\n')
            }));
        """
        const val WORKER_PLUGIN = """
            import fs from 'node:fs';
            import { setTimeout as sleep } from 'node:timers/promises';
            const workspace = process.cwd();
            const resultPath = workspace + '/result.json';
            const outside = process.env.CUA_WORKER_OUTSIDE;
            function scanWorkers() {
              const hits = [];
              for (const pid of fs.readdirSync('/proc')) {
                if (!/^[0-9]+/.test(pid)) continue;
                try {
                  const exe = fs.readlinkSync('/proc/' + pid + '/exe');
                  if (!exe.split('/').pop().startsWith('node')) continue;
                  const raw = fs.readFileSync('/proc/' + pid + '/cmdline', 'utf8').replace(/\0/g, ' ');
                  if (raw.includes('dsh-ptc-runtime-node') && raw.includes('--experimental-vm-modules')) {
                    hits.push({ pid: Number(pid), kind: raw.includes('persistent-process.js') ? 'persistent' : 'other' });
                  }
                } catch {}
              }
              return hits;
            }
            function summarize(result) {
              const output = Array.isArray(result.output)
                ? result.output.map((item) => item && item.type === 'text'
                  ? String(item.text).slice(0, 400) : { type: item && item.type }).slice(0, 20)
                : null;
              return {
                error: result.error ? { kind: result.error.kind, message: String(result.error.message || '').slice(0, 400) } : null,
                sandbox: result.sandbox ? { mode: result.sandbox.mode, denied: result.sandbox.denied } : null,
                output: output,
                value: result.value === undefined ? null : result.value,
              };
            }
            export const name = 'cua-worker-selfcheck';
            export const inject = ['ptcRuntime'];
            export function apply(ctx) {
              void (async () => {
                const out = {
                  cwd: workspace,
                  mode: null,
                  workersBefore: null,
                  first: null,
                  aborted: null,
                  workersAfter: null,
                };
                try {
                  const policy = ctx.get('sandboxPolicy')?.resolve?.();
                  out.mode = policy?.mode ?? null;
                  out.workersBefore = scanWorkers();
                  const program = "const fsmod = await import('node:fs/promises'); await fsmod.writeFile('worker-ws-ok.txt', 'WORKER_OK', 'utf8'); let denied = false; try { await fsmod.writeFile('" + outside + "', 'NO', 'utf8'); } catch { denied = true; } inspect('WORKER_OK outsideDenied=' + denied);";
                  const spec = ctx.ptcRuntime.resolve({ program, bindings: [], timeoutMs: 30000 });
                  out.first = summarize(await ctx.ptcRuntime.run(spec));
                  const controller = new AbortController();
                  const abortSpec = ctx.ptcRuntime.resolve({
                    program: 'await new Promise(function () {})',
                    bindings: [],
                    timeoutMs: 20000,
                    signal: controller.signal,
                  });
                  setTimeout(() => controller.abort(), 300);
                  out.aborted = summarize(await ctx.ptcRuntime.run(abortSpec));
                  await sleep(500);
                  out.workersAfter = scanWorkers();
                } catch (error) {
                  out.exception = String(error && error.stack || error).slice(0, 2000);
                } finally {
                  fs.writeFileSync(resultPath, JSON.stringify(out, null, 2));
                  process.exit(0);
                }
              })();
            }
        """
    }
}
