package com.meixu6693.dshdeck.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.meixu6693.dshdeck.about.ui.AboutCopy

/** 内置浏览器已经不在启动链路上;网页一律交给系统浏览器。 */
internal object InAppLinks {
    @Volatile var open: ((String) -> Boolean)? = null
}

/** 打开网页链接:交给系统浏览器。 */
internal fun openInBrowser(context: Context, url: String) {
    openInSystemBrowser(context, url)
}

/** 一定用系统浏览器打开:登录授权页要回跳,得走系统浏览器。 */
internal fun openInSystemBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, AboutCopy.NO_BROWSER, Toast.LENGTH_SHORT).show()
    }
}
