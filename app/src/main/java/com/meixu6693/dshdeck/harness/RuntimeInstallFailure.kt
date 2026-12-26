package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.R
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Only pass fixed recovery hints to the UI. npm output can include private URLs. */
internal class RuntimeInstallFailure(val hint: Int, val npmCode: String? = null) : IllegalStateException() {
    val staleMetadataPossible get() = npmCode in setOf("ETARGET", "E404", "ERESOLVE", "ENOVERSIONS")

    companion object {
        fun fromNpm(output: ByteArray, timedOut: Boolean): RuntimeInstallFailure {
            val code = npmError.find(output.decodeToString())?.groupValues?.get(1)?.uppercase()
                ?.takeIf { it in knownErrors }
            return RuntimeInstallFailure(when {
                code == "ENOSPC" -> R.string.channel_setup_space
                code == "EINTEGRITY" -> R.string.channel_setup_integrity
                code == "ERESOLVE" -> R.string.channel_setup_dependency_conflict
                code == "ETARGET" || code == "E404" || code == "ENOVERSIONS" -> R.string.channel_setup_missing_version
                code == "EACCES" || code == "EPERM" || code == "EROFS" -> R.string.channel_setup_write_failed
                timedOut || code in networkErrors -> R.string.channel_setup_network
                else -> R.string.channel_setup_install_failed
            }, code)
        }

        fun hintFor(failure: Throwable): Int? = when (failure) {
            is RuntimeInstallFailure -> failure.hint
            is RuntimeCompatibility.Rejected -> R.string.channel_setup_compatibility
            is UnknownHostException, is SocketException, is SocketTimeoutException -> R.string.channel_setup_network
            else -> null
        }

        private val npmError = Regex("""(?im)^npm\s+(?:error|err!)\s+code\s+([A-Z0-9_]+)\b""")
        private val networkErrors = setOf("ENOTFOUND", "EAI_AGAIN", "ETIMEDOUT", "ECONNRESET", "ECONNREFUSED", "ENETUNREACH")
        private val knownErrors = networkErrors + setOf(
            "ERESOLVE", "ETARGET", "E404", "ENOVERSIONS", "ENOSPC", "EINTEGRITY", "EACCES", "EPERM", "EROFS",
            "ENOENT", "ENOTEMPTY", "EEXIST", "EIO", "EOVERRIDE", "EBADENGINE", "EBADPLATFORM", "EINVALIDTAGNAME",
            "E401", "E403", "E429", "E500", "E502", "E503", "E504", "ERR_INVALID_URL", "ERR_SOCKET_TIMEOUT",
        )
    }
}
