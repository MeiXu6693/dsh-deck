package com.meixu6693.dshdeck.harness

/** 安装失败的现场记录:logcat 缓冲区会滚掉,这里落一份到 files/install.log。 */
internal fun deckInstallLog(context: android.content.Context, message: String) {
    runCatching {
        val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
        java.io.File(context.filesDir, "install.log").appendText(stamp + " " + message + "\n")
    }
}
