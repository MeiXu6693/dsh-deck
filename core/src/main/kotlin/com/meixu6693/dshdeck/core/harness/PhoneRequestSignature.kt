package com.meixu6693.dshdeck.core.harness

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 每个请求的 HMAC 签名（设计 §9 的身份签名）：密钥就是本地端点的授权 token。
 * 插件用 raw body 计算，App 侧用同一 body 校验，防止仅凭 token 的明文复用。
 */
object PhoneRequestSignature {
    const val HEADER = "x-deck-signature"

    fun sign(secret: String, body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(body).joinToString("") { byte -> "%02x".format(byte) }
    }

    /** 头部缺失时返回 null，由调用方决定是否放行旧插件；只在头部存在时做常量时间比较。 */
    fun verify(secret: String, body: ByteArray, header: String?): Boolean? {
        val value = header?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val expected = sign(secret, body)
        return MessageDigest.isEqual(expected.toByteArray(), value.toByteArray())
    }
}