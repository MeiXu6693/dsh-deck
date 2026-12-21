package com.meixu6693.dshdeck.core.harness

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The Web host signs the exact request body with its private endpoint authorization. */
object PhoneRequestSignature {
    const val HEADER = "x-deck-signature"

    fun sign(secret: String, body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(body).joinToString("") { byte -> "%02x".format(byte) }
    }

    /** Only the SDK's separate MCP client can omit the signature. */
    fun verify(secret: String, body: ByteArray, header: String?): Boolean? {
        val value = header?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val expected = sign(secret, body)
        return MessageDigest.isEqual(expected.toByteArray(), value.toByteArray())
    }
}