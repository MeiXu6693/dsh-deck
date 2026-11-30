package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.os.Build
import java.io.InputStream

/**
 * 随安装包自带的运行环境:按设备的 [Build.SUPPORTED_ABIS] 从 assets 里选对应的 rootfs;
 * 版本与 SHA-256 由 tools/sandbox/build-runtime.py 生成。
 */
class RuntimeBundle(
    val version: String,
    val sha256: String,
    /** 解出的普通文件总字节数与条目数上限(防止坏包把空间灌满)。 */
    val maxBytes: Long,
    val maxEntries: Int,
    val open: () -> InputStream,
    /** 这套资产对应的 ABI(如 arm64-v8a / x86_64);空串 = 不校验(测试直接构造)。 */
    val abi: String = "",
) {
    companion object {
        /**
         * 当前设备能用的那一套:按 [Build.SUPPORTED_ABIS] 的偏好顺序选,且只有 APK 里真的带着这套资产才算数。
         * 设备 ABI 不受支持、或包缺这套 ABI 的资产时返回 null,由调用方明确报 unsupported —— 不退回另一套 ABI 的资产。
         */
        fun bundled(context: Context): RuntimeBundle? {
            val variant = BundledRuntime.forAbis(Build.SUPPORTED_ABIS.toList()) ?: return null
            if (!hasAsset(context, variant.asset)) return null
            return RuntimeBundle(
                variant.version, variant.sha256,
                variant.fileBytes + variant.fileBytes / 4 + (64L shl 20), variant.entries + 1000,
                { context.assets.open(variant.asset) }, variant.abi,
            )
        }

        /** 只打开一下就关:确认 APK 里有没有这份资产,不读 60 MB 的内容。 */
        private fun hasAsset(context: Context, asset: String): Boolean =
            runCatching { context.assets.open(asset).close() }.isSuccess
    }
}
