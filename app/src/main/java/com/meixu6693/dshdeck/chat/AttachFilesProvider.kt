package com.meixu6693.dshdeck.chat

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import java.io.File

/** 仅供 Web 上传时的系统相机临时写入单张照片，不开放工作区。 */
class AttachFilesProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r" && uri.pathSegments.firstOrNull() != CAMERA) throw SecurityException("read-only")
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        /** 和 attach_files.xml 里的 name 一致:地址的第一段。 */
        private const val CAMERA = "camera"

        private fun authority(packageName: String) = "$packageName.attachfiles"

        fun newCameraUri(context: Context): Uri {
            val dir = File(context.cacheDir, "attach/camera").apply { mkdirs() }
            val stale = System.currentTimeMillis() - 24 * 3600_000L
            dir.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
            val file = File.createTempFile("IMG_", ".jpg", dir)
            return FileProvider.getUriForFile(context, authority(context.packageName), file)
        }

        fun discardCamera(context: Context, uri: Uri) {
            if (uri.authority != authority(context.packageName)) return
            val path = uri.pathSegments
            if (path.size != 2 || path.first() != CAMERA) return
            val name = path.last()
            if (!name.startsWith("IMG_") || !name.endsWith(".jpg") || '/' in name) return
            File(context.cacheDir, "attach/camera/$name").delete()
        }
    }
}
