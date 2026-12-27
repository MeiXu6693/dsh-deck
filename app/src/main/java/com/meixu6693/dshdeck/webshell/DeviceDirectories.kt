package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import com.meixu6693.dshdeck.settings.AuthorizedDeviceDirectory
import com.meixu6693.dshdeck.settings.DeviceDirectory
import com.meixu6693.dshdeck.settings.DeviceDirectoryStore
import org.json.JSONArray
import org.json.JSONObject

/** The dialog edits the same device grants that the guest mount / helper watches. */
internal class DeviceDirectories(private val context: Context) {
    private val store = DeviceDirectoryStore.get(context)
    private val native get() = NativeDirectoryMounts.enabled
    private val user get() = android.os.Process.myUid() / 100000

    fun add(uri: Uri) {
        require(uri.scheme == "content" && uri.authority == "com.android.externalstorage.documents")
        val id = DocumentsContract.getTreeDocumentId(uri)
        require(id.startsWith("primary:"))
        val relative = id.removePrefix("primary:")
        require(relative.isNotBlank() && !relative.endsWith('/'))
        val path = "/sdcard/$relative"
        if (native) NativeDirectoryMounts.relativePaths(listOf(AuthorizedDeviceDirectory(path, false)), user)
        store.save(DeviceDirectory(path, relative.substringAfterLast('/').trim().take(100), "", "user"))
    }

    fun edit(input: JSONObject) {
        val path = input.getString("path")
        val item = store.directories().first { it.path == path }
        val allowed = input.getBoolean("allowed")
        val writable = allowed && input.getBoolean("writable")
        val rightsChanged = item.allowed != allowed || item.writable != writable
        if (native && allowed && rightsChanged) {
            if (!item.allowed || writable) require(NativeDirectoryMounts.hasAccess())
            val others = store.authorizationSnapshot().directories.filterNot { it.path == path }
            NativeDirectoryMounts.relativePaths(others + AuthorizedDeviceDirectory(path, writable), user)
        }
        val updated = item.copy(name = input.getString("name").trim(), description = input.getString("description").trim())
        if (updated != item) store.save(updated, path)
        if (rightsChanged) store.setAuthorization(path, allowed, writable)
    }

    fun remove(path: String) = store.remove(path)

    fun state(retry: Boolean = false): JSONObject {
        val snapshot = store.authorizationSnapshot()
        val mounted = if (native) WebShellHostKeeper.current()?.phoneMounts else null
        val access = !native || NativeDirectoryMounts.hasAccess()
        val statuses = when {
            native -> {
                mounted?.checkAccess()
                if (retry && mounted != null) NativeDirectoryMounts.retry()
                if (access && mounted?.access == true && mounted.revision == snapshot.revision) mounted.statuses
                else emptyMap()
            }
            else -> {
                val hub = PhoneServices.of(context).hub
                if (!hub.syncDeviceFiles()) emptyMap() else snapshot.directories.associate { entry ->
                    entry.path to runCatching {
                        hub.listFiles(entry.path, null, 1).getString("status").orEmpty()
                    }.getOrDefault("unknown")
                }
            }
        }
        val items = JSONArray()
        for (item in store.directories()) {
            val status = when {
                !item.allowed -> "off"
                !access -> "permission"
                native && mounted == null -> "next_start"
                else -> statuses[item.path] ?: "pending"
            }
            items.put(JSONObject().put("path", item.path).put("name", item.name)
                .put("description", item.description).put("allowed", item.allowed)
                .put("writable", item.writable).put("status", status))
        }
        return JSONObject().put("native", native).put("access", access).put("mounted", mounted != null)
            .put("supported", !native || Build.VERSION.SDK_INT >= 30).put("items", items)
    }
}
