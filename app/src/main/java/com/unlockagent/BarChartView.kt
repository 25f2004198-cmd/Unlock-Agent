package com.unlockagent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** A small bar chart: one bar per label, value written above each bar. */
class BarChartView(context: Context) : View(context) {
    private var labels: List<String> = emptyList()
    private var values: List<Float> = emptyList()
    private var valueText: List<String> = emptyList()
    private var highlightLast = true

    private val density = resources.displayMetrics.density
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }
    private val barDim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent); alpha = 140 }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.muted)
        textSize = 11 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    fun setData(labels: List<String>, values: List<Float>, valueText: List<String>) {
        this.labels = labels
        this.values = values
        this.valueText = valueText
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (150 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (values.isEmpty()) return
        val top = 18 * density
        val bottom = height - 20 * density
        val slot = width.toFloat() / values.size
        val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
        values.forEachIndexed { i, v ->
            val cx = slot * i + slot / 2
            val h = (bottom - top) * (v / max)
            val w = slot * 0.5f
            val paint = if (highlightLast && i == values.lastIndex) bar else barDim
            canvas.drawRoundRect(RectF(cx - w / 2, bottom - h, cx + w / 2, bottom), 4 * density, 4 * density, paint)
            canvas.drawText(valueText.getOrElse(i) { "" }, cx, bottom - h - 4 * density, text)
            canvas.drawText(labels.getOrElse(i) { "" }, cx, height - 4 * density, text)
        }
    }
}
