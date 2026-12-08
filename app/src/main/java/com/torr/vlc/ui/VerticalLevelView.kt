package com.torr.vlc.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Вертикальный индикатор уровня: дорожка, заливка снизу и кружок.
 * Используется для громкости и яркости вместо центральной плашки.
 */
class VerticalLevelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33FFFFFF
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7FB0FF.toInt()
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }

    var value: Float = 0.5f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val trackW = dp(5f)
        val left = (w - trackW) / 2f
        val radius = trackW / 2f

        canvas.drawRoundRect(left, 0f, left + trackW, h, radius, radius, trackPaint)

        val fillH = (h * value).coerceIn(0f, h)
        if (fillH > 0f) {
            canvas.drawRoundRect(
                left, h - fillH, left + trackW, h,
                min(radius, fillH / 2f), min(radius, fillH / 2f), fillPaint
            )
        }
        val cy = (h - fillH).coerceIn(dp(7f), h - dp(7f))
        canvas.drawCircle(w / 2f, cy, dp(7f), thumbPaint)
    }
}
