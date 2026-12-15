package com.meixu6693.dshdeck.harness

/**
 * 运行环境通道,对应 npm 上的 dist-tag。
 *
 * 原来的签名发布目录已退役,首启和设置页都只按这里的 tag 去 npm 解析版本。
 */
internal enum class HarnessChannel(val tag: String) {
    Latest("latest"),
    Alpha("alpha");

    companion object {
        fun fromTag(tag: String?): HarnessChannel? = entries.firstOrNull { it.tag == tag }

        fun inferFromVersion(version: String): HarnessChannel =
            if (version.substringAfter('-', "").substringBefore('.').substringBefore('-').equals("alpha", ignoreCase = true)) Alpha
            else Latest
    }
}
