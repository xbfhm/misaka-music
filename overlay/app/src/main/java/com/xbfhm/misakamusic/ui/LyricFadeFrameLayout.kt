package com.xbfhm.misakamusic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * 歌词上下边缘「像素透明度渐隐」容器 (借鉴 GitHub 开源播放器 OuterTune 的 FadingEdge 实现,
 * 原生 View 版等价于 Compose 的 CompositingStrategy.Offscreen + BlendMode.DstIn):
 *
 * 与过去在歌词上盖一层「黑色渐变遮罩 View」不同, DST_IN 是把歌词文字自身的 alpha 渐变为 0,
 * 因此无论下面是封面模糊背景还是底部深色渐隐底衬, 歌词都会自然溶解进去, 绝不会出现黑带或色差接缝。
 */
class LyricFadeFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density
    private val topFadePx = 64f * density
    private val bottomFadePx = 92f * density

    private val layerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var gradient: LinearGradient? = null
    private var builtHeight = -1

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (h > 0 && (h != builtHeight || w != oldw)) {
            builtHeight = h
            val topFrac = (topFadePx / h).coerceIn(0.02f, 0.45f)
            val bottomStartFrac = (1f - bottomFadePx / h).coerceIn(topFrac + 0.1f, 0.98f)
            gradient = LinearGradient(
                0f, 0f, 0f, h.toFloat(),
                intArrayOf(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.BLACK,
                    android.graphics.Color.BLACK,
                    android.graphics.Color.TRANSPARENT
                ),
                floatArrayOf(0f, topFrac, bottomStartFrac, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) {
            super.dispatchDraw(canvas)
            return
        }
        fadePaint.shader = gradient
        val sc = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), layerPaint)
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fadePaint)
        canvas.restoreToCount(sc)
    }
}
