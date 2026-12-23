package com.example.skyline

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Равномерная сетка cols x rows: каждый ребёнок получает одинаковую ячейку.
 * Дети сверх cols*rows не показываются (нужно при перетаскивании на полную страницу).
 */
class GridPage(context: Context, val cols: Int, val rows: Int) : ViewGroup(context) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        val cw = width / cols
        val ch = height / rows
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY)
            )
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = (r - l) / cols
        val ch = (b - t) / rows
        for (i in 0 until childCount) {
            val child: View = getChildAt(i)
            if (i >= cols * rows) {
                child.layout(0, 0, 0, 0)
                continue
            }
            val col = i % cols
            val row = i / cols
            child.layout(col * cw, row * ch, (col + 1) * cw, (row + 1) * ch)
        }
    }
}
