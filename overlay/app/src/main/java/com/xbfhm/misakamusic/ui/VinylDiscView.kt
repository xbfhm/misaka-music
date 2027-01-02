package com.xbfhm.misakamusic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * 黑胶唱片底盘 (网易云经典唱片风, 纯 Canvas 绘制)。
 * 只画静止的唱盘凹槽与玻璃反光, 中间的封面图由外层容器控制旋转, 两者叠放效果真实且无卡顿。
 */
class VinylDiscView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) / 2f

        // 外圈柔和黑胶质感径向渐变
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, r,
            intArrayOf(Color.parseColor("#2A2B31"), Color.parseColor("#141519"), Color.parseColor("#0C0D10")),
            floatArrayOf(0.0f, 0.68f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r - paint.strokeWidth, paint)
        paint.shader = null

        // 唱盘同心细凹槽
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (resources.displayMetrics.density * 0.7f).coerceAtLeast(1f)
        var rr = r * 0.63f
        var i = 0
        while (rr < r * 0.97f) {
            paint.color = if (i % 4 == 0) Color.argb(34, 255, 255, 255) else Color.argb(22, 255, 255, 255)
            canvas.drawCircle(cx, cy, rr, paint)
            rr += resources.displayMetrics.density * 2.1f
            i++
        }

        // 外圈玻璃高光细边
        paint.strokeWidth = (resources.displayMetrics.density * 1f).coerceAtLeast(1f)
        paint.color = Color.argb(60, 255, 255, 255)
        canvas.drawCircle(cx, cy, r - paint.strokeWidth / 2f, paint)

        // 内标圈细线
        paint.color = Color.argb(45, 255, 255, 255)
        canvas.drawCircle(cx, cy, r * 0.615f, paint)
        paint.style = Paint.Style.FILL
    }
}
