package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap

/** Fit the complete frame inside the window. New bitmaps need a redraw without a layout pass. */
internal class PhonePreviewFrame(context: Context) : android.view.View(context) {
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val dst = android.graphics.RectF()

    var bitmap: Bitmap? = null
        set(value) {
            if (field === value) return
            field = value
            invalidate()
        }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val source = bitmap ?: return
        if (source.isRecycled || width == 0 || height == 0) return
        val fit = minOf(width.toFloat() / source.width, height.toFloat() / source.height)
        val drawWidth = source.width * fit
        val drawHeight = source.height * fit
        dst.set(
            (width - drawWidth) / 2f,
            (height - drawHeight) / 2f,
            (width + drawWidth) / 2f,
            (height + drawHeight) / 2f,
        )
        canvas.drawBitmap(source, null, dst, paint)
    }
}
