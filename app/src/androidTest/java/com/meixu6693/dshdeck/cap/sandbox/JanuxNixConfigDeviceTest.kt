package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.core.sandbox.JanuxRuntime
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real Janux entry filter and Nix parser on a disposable copy, without fetching packages. */
@RunWith(AndroidJUnit4::class)
class JanuxNixConfigDeviceTest : DevRuntimeTest() {
    @Test fun nixReadsTheUpgradedSystemFileAndLocalOverrides() = runBlocking {
        assumeTrue(BundledRuntime.backend == GuestBackend.Janux)
        requireReady()
        withRuntimeCopy { store ->
            val runtime = JanuxRuntime(
                File(context.applicationInfo.nativeLibraryDir, BundledRuntime.backend.library), store, AndroidFdSys.gate,
            )
            val env = GuestEnvironment.base(home = "/tmp/deck-nix-probe", network = false)
            suspend fun setting(name: String): String {
                val result = runtime.run(store, listOf("/usr/bin/nix", "config", "show", name), "/", env, 30_000)
                assertEquals(name, 0, result.exitCode)
                return result.output.decodeToString().trim().lineSequence().last()
            }
            try {
                val old = "max-jobs = 0\nrequire-sigs = true\n"
                runtime.writeFile(store, "/etc/nix/nix.conf", old.encodeToByteArray(), 420)
                runtime.writeFile(store, "/etc/nix/nix.local.conf", "connect-timeout = 9\n".encodeToByteArray())
                val stores = setting("substituters")
                assertTrue(DownloadMirror.NIX_STORES.all { it in stores })
                assertTrue("flakes" in setting("experimental-features"))
                assertTrue(setting("require-sigs") == "true")
                assertTrue(setting("connect-timeout") == "9")
            } finally {
                runtime.shutdownAll()
            }
        }
    }
}
