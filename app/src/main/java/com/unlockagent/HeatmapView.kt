package com.unlockagent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Unlocks per hour for each day: rows = days, columns = hours 0–23; darker = more unlocks. */
class HeatmapView(context: Context) : View(context) {
    private var rows: List<Pair<String, IntArray>> = emptyList()
    private val density = resources.displayMetrics.density
    private val cell = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = context.getColor(R.color.accent)
    private val empty = context.getColor(R.color.stroke)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.muted)
        textSize = 10 * resources.displayMetrics.scaledDensity
    }
    private val labelWidth = 34 * density
    private val rowHeight = 16 * density
    private val gap = 2 * density

    fun setData(rows: List<Pair<String, IntArray>>) {
        this.rows = rows
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (rows.size * (rowHeight + gap) + 16 * density).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    override fun onDraw(canvas: Canvas) {
        if (rows.isEmpty()) return
        val max = rows.maxOf { r -> r.second.maxOrNull() ?: 0 }.coerceAtLeast(1)
        val cellW = (width - labelWidth) / 24f
        rows.forEachIndexed { r, (label, hours) ->
            val top = r * (rowHeight + gap)
            canvas.drawText(label, 0f, top + rowHeight * 0.75f, text)
            hours.forEachIndexed { h, count ->
                if (count == 0) {
                    cell.color = empty
                    cell.alpha = 90
                } else {
                    cell.color = accent
                    cell.alpha = (60 + 195 * count / max).coerceAtMost(255)
                }
                val left = labelWidth + h * cellW
                canvas.drawRoundRect(RectF(left, top, left + cellW - gap, top + rowHeight), 2 * density, 2 * density, cell)
            }
        }
        // Hour marks along the bottom.
        val y = rows.size * (rowHeight + gap) + 12 * density
        listOf(0, 6, 12, 18).forEach { h -> canvas.drawText("%02d".format(h), labelWidth + h * cellW, y, text) }
    }
}
