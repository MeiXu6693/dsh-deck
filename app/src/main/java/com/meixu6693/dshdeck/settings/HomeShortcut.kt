package com.meixu6693.dshdeck.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.PersistableBundle
import android.os.Process
import android.util.AtomicFile
import android.util.Base64
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SharedAppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

/** One mutable pinned shortcut per installation. Android owns pinning, removal and the label. */
internal object HomeShortcut {
    const val METHOD = "homeShortcut"
    private const val ID = "deck.home"
    private const val IMAGE = "deck.image"
    private const val SIZE = 192
    private const val USAGE = "Append --arg set with --extra name:s:LABEL and/or --extra color:s:RRGGBB or --extra image:s:PATH. " +
        "For a user image in DSH, copy it to a new file made by mktemp /tmp/deck-icon.XXXXXXXX in Appine, " +
        "use that temporary path, then remove the copy. For ADB use --extra data:s:BASE64 of a small thumbnail. " +
        "Use --arg reset for the original name and icon. First pin requires Deck in foreground and user confirmation."

    fun queryCommand(context: Context) =
        "content call --user ${Process.myUid() / 100_000} --uri content://${context.packageName}.helper --method $METHOD"

    internal fun validName(name: String) = name.isNotBlank() && name.length <= 80 &&
        name.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
    internal fun validStage(path: String) = Regex("/tmp/deck-icon[.][a-zA-Z0-9]{8}").matches(path)
    private fun images(context: Context) = File(context.noBackupFilesDir, "home-shortcut")
    private fun ShortcutManager.home() = pinnedShortcuts.firstOrNull { it.id == ID }
    private fun result(status: String) = Bundle().apply { putString("status", status) }

    @Synchronized
    fun call(context: Context, action: String?, extras: Bundle?): Bundle = try {
        val manager = checkNotNull(context.getSystemService(ShortcutManager::class.java))
        val pinned = manager.home()
        when {
            action == null -> result(if (pinned != null) "pinned" else "not_pinned").apply {
                putString("name", pinned?.shortLabel?.toString())
                putBoolean("canPin", manager.isRequestPinShortcutSupported)
                putString("usage", USAGE)
            }
            action == "reset" && pinned == null -> result("not_pinned")
            action == "reset" && extras.isNullOrEmpty() -> change(context, manager, pinned, null)
            action == "set" && !extras.isNullOrEmpty() -> change(context, manager, pinned, extras)
            else -> result("invalid_request")
        }
    } catch (_: IllegalArgumentException) {
        result("invalid_name_or_image")
    } catch (_: Exception) {
        result("shortcut_unavailable")
    }

    private fun Bundle?.isNullOrEmpty() = this == null || isEmpty

    private fun change(context: Context, manager: ShortcutManager, pinned: ShortcutInfo?, args: Bundle?): Bundle {
        if (pinned == null && !manager.isRequestPinShortcutSupported) return result("pin_unsupported")
        val keys = args?.keySet().orEmpty()
        require(keys.all { it in setOf("name", "color", "image", "data") && args?.getString(it) != null })
        require(keys.count { it != "name" } <= 1)
        val label = args?.getString("name")?.trim() ?: (if (args != null) pinned?.shortLabel?.toString() else null)
            ?: context.getString(R.string.app_name)
        require(validName(label))
        val builder = ShortcutInfo.Builder(context, ID)
            .setShortLabel(label)
            .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        val folder = images(context)
        val previous = pinned?.extras?.getString(IMAGE)
        val bitmap = when {
            "color" in keys -> coloredMark(context, args!!.getString("color")!!)
            "image" in keys -> thumbnail(loadStaged(context, args!!.getString("image")!!))
            "data" in keys -> thumbnail(Base64.decode(args!!.getString("data")!!, Base64.DEFAULT))
            else -> null
        }
        // Omitting the icon on a partial update keeps Android's existing bitmap.
        val key = when {
            bitmap != null -> {
                builder.setIcon(Icon.createWithBitmap(bitmap))
                save(folder, bitmap)
            }
            args == null || pinned == null -> {
                builder.setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
                null
            }
            else -> previous
        }
        builder.setExtras(PersistableBundle().apply { putString(IMAGE, key.orEmpty()) })
        val shortcut = builder.build()
        val status = if (pinned == null) {
            if (manager.requestPinShortcut(shortcut, null)) "awaiting_user" else "pin_unavailable"
        } else {
            if (manager.updateShortcuts(listOf(shortcut))) "updated" else "rate_limited"
        }
        // Retain the active copy if a change was rejected. Never pin automatically on a later launch.
        val keep = if (status == "updated" || status == "awaiting_user") key else previous
        folder.listFiles()?.filter { it.name != keep }?.forEach { it.delete() }
        return result(status)
    }

    private fun coloredMark(context: Context, rgb: String): Bitmap {
        require(Regex("[0-9a-fA-F]{6}").matches(rgb))
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val background = Color.parseColor("#$rgb")
        bitmap.eraseColor(background)
        val mark = checkNotNull(context.getDrawable(R.drawable.dsh_brand_mark)).mutate()
        mark.setTint(if (Color.luminance(background) > 0.18f) Color.BLACK else Color.WHITE)
        mark.setBounds(SIZE / 5, SIZE / 5, SIZE * 4 / 5, SIZE * 4 / 5)
        mark.draw(Canvas(bitmap))
        return bitmap
    }

    private fun thumbnail(data: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        require(bounds.outWidth in 1..1024 && bounds.outHeight in 1..1024)
        val image = requireNotNull(BitmapFactory.decodeByteArray(data, 0, data.size))
        return android.media.ThumbnailUtils.extractThumbnail(image, SIZE, SIZE)
    }

    // Read only a user-staged regular file in the guest. No guest path is opened on Android.
    private fun loadStaged(context: Context, path: String): ByteArray {
        require(validStage(path))
        val script = """
            import base64, io, os, stat, sys
            from PIL import Image, ImageOps
            fd = os.open(sys.argv[1], os.O_NOFOLLOW | os.O_NONBLOCK | os.O_RDONLY)
            meta = os.fstat(fd)
            if not stat.S_ISREG(meta.st_mode) or meta.st_nlink != 1 or meta.st_size > 32*1024*1024: sys.exit(1)
            with os.fdopen(fd, 'rb') as f, Image.open(f) as image:
                if image.width * image.height > 64_000_000: sys.exit(1)
                image.thumbnail((1024, 1024))
                icon = ImageOps.fit(ImageOps.exif_transpose(image).convert('RGBA'), (192, 192))
                buf = io.BytesIO()
                icon.save(buf, 'PNG')
                print(base64.b64encode(buf.getvalue()).decode('ascii'))
        """.trimIndent()
        val store = SandboxDirs(context).rootfs
        val output = runBlocking {
            SharedAppineRuntime.run(store, listOf("/usr/bin/python3", "-I", "-c", script, path), "/",
                AppineEnvironment.base(network = false), timeoutMs = 10_000, outputLimit = 256 * 1024)
        }
        require(!output.timedOut && output.exitCode == 0 && output.droppedBytes == 0L)
        return Base64.decode(output.output, Base64.DEFAULT)
    }

    private fun save(folder: File, bitmap: Bitmap): String {
        val bytes = ByteArrayOutputStream().apply { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)) }.toByteArray()
        val key = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val file = AtomicFile(File(folder, key))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        return key
    }

    /** Only refresh a shortcut still pinned by the user, using its own previously saved image. */
    @Synchronized
    fun refreshAfterUpdate(context: Context) {
        val folder = images(context)
        if (!folder.isDirectory) return
        @Suppress("DEPRECATION")
        val updated = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (folder.lastModified() >= updated) return
        val manager = checkNotNull(context.getSystemService(ShortcutManager::class.java))
        val pinned = manager.home() ?: return
        val key = pinned.extras?.getString(IMAGE) ?: return
        if (!key.matches(Regex("[0-9a-f]{64}"))) return
        val bitmap = thumbnail(AtomicFile(File(folder, key)).readFully())
        val entry = ShortcutInfo.Builder(context, ID).setIcon(Icon.createWithBitmap(bitmap)).build()
        if (manager.updateShortcuts(listOf(entry))) folder.setLastModified(updated)
    }
}
