package com.meixu6693.dshdeck.webshell

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.cap.sandbox.FileTooLarge
import com.meixu6693.dshdeck.cap.web.WebDownloads as DownloadNames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import android.widget.Toast

/**
 * 网页上的下载:交给系统下载管理器(DSH 页面和 App 内网页页共用)。
 * 带上网页给的 User-Agent 和这一站点的 Cookie,和从浏览器里直接下载一样。
 */
internal object WebDownloads {

    private const val TAG = "DeckWebDownloads"

    fun install(activity: ComponentActivity, view: WebView, origins: Set<String>): androidx.webkit.ScriptHandler? {
        val blobs = WebBlob(view, origins)
        view.setDownloadListener { url, agent, disposition, mime, _ ->
            if (url.startsWith("blob:")) {
                activity.lifecycleScope.launch {
                    try {
                        val file = blobs.save(url, disposition, mime)
                        toast(activity, "已保存到 ${file.savedAs}")
                    } catch (_: FileTooLarge) {
                        toast(activity, "文件超过 100 MB，未保存")
                    } catch (_: TimeoutCancellationException) {
                        toast(activity, "下载超时，请重试")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        toast(activity, "网页文件已失效或无法保存，请重新下载")
                    }
                }
            } else {
                start(activity, url, agent, disposition, mime)
            }
        }
        return blobs.registration
    }

    private fun start(context: Context, url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast(context, "网页生成的下载链接暂不支持")
            return
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null) {
            toast(context, "这个链接不能下载")
            return
        }
        val fileName = DownloadNames.fileName(contentDisposition, url, mimeType)
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            .setAllowedOverMetered(true)
        mimeType?.takeIf { it.isNotBlank() }?.let { request.setMimeType(it) }
        userAgent?.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("User-Agent", it) }
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
            ?.let { request.addRequestHeader("Cookie", it) }
        val manager = context.getSystemService(DownloadManager::class.java)
        if (manager == null) {
            toast(context, "下载服务不可用")
            return
        }
        runCatching { manager.enqueue(request) }
            .onSuccess { toast(context, "已开始下载：" + fileName) }
            .onFailure { failure ->
                Log.w(TAG, "download failed", failure)
                toast(context, "下载失败")
            }
    }

    private fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}