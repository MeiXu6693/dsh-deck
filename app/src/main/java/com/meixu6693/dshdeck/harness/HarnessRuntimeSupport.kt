package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.BuildConfig
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The installed version, its directory identity and the channel that selected it. */
internal data class HarnessRuntimeIdentity(
    val version: String,
    val payloadSha256: String,
    val channel: HarnessChannel,
)

/** 安装失败的现场记录:logcat 缓冲区会滚掉,这里落一份到 files/install.log。 */
internal fun deckInstallLog(context: android.content.Context, message: String) {
    runCatching {
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        java.io.File(context.filesDir, "install.log").appendText(stamp + " " + message + "\n")
    }
}

/** 运行环境包导入时的验签公钥。 */
internal fun signingKey(): PublicKey = KeyFactory.getInstance("RSA").generatePublic(
    X509EncodedKeySpec(Base64.getDecoder().decode(BuildConfig.HARNESS_RUNTIME_PUBLIC_KEY)),
)
