package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.R
import org.junit.Assert.*
import org.junit.Test
import java.net.UnknownHostException

class RuntimeInstallFailureTest {
    @Test fun npmOnlyUsesErrorCodesForRecoveryHints() {
        fun hint(output: String, timeout: Boolean = false): Int {
            val failure = RuntimeInstallFailure.fromNpm(output.encodeToByteArray(), timeout)
            assertNull(failure.message)
            return failure.hint
        }
        assertEquals(R.string.channel_setup_space, hint("npm error code ENOSPC"))
        assertEquals(R.string.channel_setup_integrity, hint("npm ERR! code EINTEGRITY"))
        assertEquals(R.string.channel_setup_network, hint("fetch\nnpm error code EAI_AGAIN"))
        assertEquals(R.string.channel_setup_network, hint("", timeout = true))
        assertEquals(R.string.channel_setup_install_failed, hint("fetch /ENOSPC/package"))
    }

    @Test fun compatibilityRejectionIsNotANetworkProblem() {
        val rejected = RuntimeCompatibility.Rejected(RuntimeCompatibility.Verdict("pending", "internal"))
        assertEquals(R.string.channel_setup_compatibility, RuntimeInstallFailure.hintFor(rejected))
        assertEquals(R.string.channel_setup_network, RuntimeInstallFailure.hintFor(UnknownHostException()))
        assertNull(RuntimeInstallFailure.hintFor(IllegalStateException()))
    }
}
