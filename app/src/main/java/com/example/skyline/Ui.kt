package com.example.skyline

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun rounded(color: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

fun View.haptic() {
    performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
}

/** iOS-подобный эффект нажатия: иконка слегка уменьшается. */
@SuppressLint("ClickableViewAccessibility")
fun View.pressScale() {
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(100).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        false
    }
}

/** Точки-индикаторы страниц под сеткой. */
class PageDots(context: Context) : View(context) {
    var count: Int = 1
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }
    var selected: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val radius = context.dpf(3.5f)
    private val gap = context.dpf(14f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((count * gap).toInt(), (gap * 1.5f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val startX = width / 2f - (count - 1) * gap / 2f
        for (i in 0 until count) {
            paint.alpha = if (i == selected) 255 else 110
            canvas.drawCircle(startX + i * gap, height / 2f, radius, paint)
        }
    }
}
