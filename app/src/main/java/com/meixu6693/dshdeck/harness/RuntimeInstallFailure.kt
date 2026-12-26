package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.R
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Only pass fixed recovery hints to the UI. npm output can include private URLs. */
internal class RuntimeInstallFailure(val hint: Int) : IllegalStateException() {
    companion object {
        fun fromNpm(output: ByteArray, timedOut: Boolean): RuntimeInstallFailure {
            val code = npmError.find(output.decodeToString())?.groupValues?.get(1)
            return RuntimeInstallFailure(when {
                code == "ENOSPC" -> R.string.channel_setup_space
                code == "EINTEGRITY" -> R.string.channel_setup_integrity
                timedOut || code in networkErrors -> R.string.channel_setup_network
                else -> R.string.channel_setup_install_failed
            })
        }

        fun hintFor(failure: Throwable): Int? = when (failure) {
            is RuntimeInstallFailure -> failure.hint
            is RuntimeCompatibility.Rejected -> R.string.channel_setup_compatibility
            is UnknownHostException, is SocketException, is SocketTimeoutException -> R.string.channel_setup_network
            else -> null
        }

        private val npmError = Regex("""(?im)^npm\s+(?:error|err!)\s+code\s+([A-Z0-9_]+)\b""")
        private val networkErrors = setOf("ENOTFOUND", "EAI_AGAIN", "ETIMEDOUT", "ECONNRESET", "ECONNREFUSED", "ENETUNREACH")
    }
}
