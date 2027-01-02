package com.xbfhm.misakamusic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** 迷你播放键外圈的圆环进度 (网易云迷你条同款: 播放进度绕播放键一圈)。 */
class PlayProgressRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(45, 255, 255, 255)
        strokeCap = Paint.Cap.ROUND
    }
    private val progPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    var progress: Float = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    var accentColor: Int = Color.WHITE
        set(v) { field = v; progPaint.color = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val stroke = 2.2f * d
        trackPaint.strokeWidth = stroke
        progPaint.strokeWidth = stroke
        val pad = stroke / 2f + 1f
        rect.set(pad, pad, width - pad, height - pad)
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        if (progress > 0f) {
            canvas.drawArc(rect, -90f, 360f * progress, false, progPaint)
        }
    }
}
