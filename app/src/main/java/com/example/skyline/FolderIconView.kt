package com.example.skyline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Иконка папки: полупрозрачный квадрат с мини-иконками 3x3 внутри, как в iOS. */
class FolderIconView(context: Context, private val apps: List<AppEntry>) : View(context) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmaps = arrayOfNulls<Bitmap>(9)
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val mini = (w * 0.26f).toInt().coerceAtLeast(8)
        apps.take(9).forEachIndexed { i, app ->
            IconLoader.loadBitmap(context, app, mini) { b ->
                bitmaps[i] = b
                invalidate()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        rect.set(0f, 0f, w, height.toFloat())
        canvas.drawRoundRect(rect, w * 0.24f, w * 0.24f, bgPaint)

        val pad = w * 0.09f
        val gap = w * 0.03f
        val cell = (w - 2 * pad - 2 * gap) / 3f
        for (i in 0 until 9) {
            val b = bitmaps[i] ?: continue
            val col = i % 3
            val row = i / 3
            val l = pad + col * (cell + gap)
            val t = pad + row * (cell + gap)
            rect.set(l, t, l + cell, t + cell)
            canvas.drawBitmap(b, null, rect, bmpPaint)
        }
    }
}
