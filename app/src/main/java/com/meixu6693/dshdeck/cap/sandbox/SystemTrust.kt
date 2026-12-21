package com.meixu6693.dshdeck.cap.sandbox

import android.util.Base64
import java.security.KeyStore

/** Bootstrap apt before Debian installs ca-certificates. Export only public system roots. */
internal fun systemTrustPem(): ByteArray {
    val store = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
    val roots = buildString {
        for (alias in store.aliases().asSequence()) {
            if (!alias.startsWith("system:")) continue
            val certificate = store.getCertificate(alias) ?: continue
            appendLine("-----BEGIN CERTIFICATE-----")
            Base64.encodeToString(certificate.encoded, Base64.NO_WRAP).chunked(64).forEach { appendLine(it) }
            appendLine("-----END CERTIFICATE-----")
        }
    }
    check(roots.isNotEmpty()) { "No Android system certificates available for Debian HTTPS" }
    return roots.encodeToByteArray()
}
