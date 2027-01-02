package com.xbfhm.misakamusic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * 波形进度条 (namida 风格 Waveform Seekbar)
 *
 * 由于是流媒体音源、无本地音频文件, 用「歌曲 id 作为随机种子」生成稳定的伪随机波形,
 * 使同一首歌的波形保持一致、不同歌曲波形各异, 视觉上接近真实波形图。
 *
 * 已播放部分用主题色(封面取色)填充, 未播放部分用半透明灰。
 * 支持点击/拖动定位 (拖动结束才回调 seek, 避免流媒体频繁请求)。
 *
 * ★ v4.2.0 改进:
 *  - 公开 [isDragging]: 播放页的定时刷新在拖动期间不再回写 progress
 *    (旧实现拖动过程中每 0.5s 被 ticker 抢回原位置, 手感像「拖不动」);
 *  - 拖动时显示时间气泡 + 播放头光点, 松手即贴合主题色;
 *  - 播放头附近的波形柱微微放大, 拖动有触感反馈 (CLOCK_TICK);
 *  - 去掉 setLayerType(SOFTWARE): 让波形走硬件 GPU 绘制, 更顺滑也更省电。
 */
class WaveSeekBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val unplayedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val rect = RectF()
    private val bubbleRect = RectF()

    private val density = resources.displayMetrics.density
    private val touchSlop = 8 * density

    private var bars = FloatArray(80) { 0.15f + 0.85f * abs(sin(it * 0.7f)) }

    var max: Int = 1000
        set(value) { field = value.coerceAtLeast(1); invalidate() }
    var progress: Int = 0
        set(value) { field = value.coerceIn(0, max); invalidate() }

    var accentColor: Int = Color.WHITE
        set(value) { field = value; invalidate() }

    /** 简洁模式: 只画细轨道 + 已播放条 + 白色圆点 (网易云/Apple 风, 不画密集波形柱) */
    var minimalMode: Boolean = false
        set(value) { field = value; invalidate() }

    var onSeekListener: ((Int) -> Unit)? = null

    /** 是否正在拖动 (供页面 ticker 判断: 拖动期间不要覆盖进度) */
    var isDragging: Boolean = false
        private set

    private var downX = 0f

    init {
        playedPaint.color = Color.WHITE
        // Namida 风格: 未播放部分用更淡的白色, 与深色背景形成微妙层次
        unplayedPaint.color = Color.argb(52, 255, 255, 255)
        headPaint.color = Color.WHITE
        bubblePaint.color = Color.argb(214, 22, 22, 26)
        bubbleStrokePaint.strokeWidth = 1f * density
        textPaint.textSize = 11 * resources.displayMetrics.scaledDensity
    }

    /** 根据歌曲 id 生成稳定的波形数据 */
    fun setWaveform(seed: Long) {
        val rnd = Random(seed.toInt())
        bars = FloatArray(80) { i ->
            val base = 0.35f + 0.35f * abs(sin(i * 0.45f + (seed % 10).toFloat()))
            val spike = 0.3f * abs(rnd.nextFloat())
            (base + spike).coerceIn(0.12f, 0.98f)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return

        if (minimalMode) {
            drawMinimal(canvas, w, h)
            return
        }

        playedPaint.color = accentColor
        val barW = w / bars.size
        val gap = barW * 0.28f
        val barDrawW = barW - gap
        val playedRatio = if (max > 0) progress.toFloat() / max else 0f
        val headX = (playedRatio.coerceIn(0f, 1f)) * w
        val headBar = playedRatio * bars.size

        for (i in bars.indices) {
            val centerX = i * barW + barW / 2f
            // 播放头附近的柱体微微放大, 让进度位置更醒目
            val dist = abs(i + 0.5f - headBar)
            val boost = if (dist < 2.2f) (1f - dist / 2.2f) * 0.22f else 0f
            val barH = h * (bars[i] * (1f + boost)).coerceAtMost(0.98f)
            val top = (h - barH) / 2f
            rect.set(centerX - barDrawW / 2f, top, centerX + barDrawW / 2f, top + barH)
            val barRatio = (i + 0.5f) / bars.size
            val paint = if (barRatio <= playedRatio) playedPaint else unplayedPaint
            canvas.drawRoundRect(rect, barDrawW / 2f, barDrawW / 2f, paint)
        }

        // 播放头光点 (拖动时更亮更大)
        val headR = (if (isDragging) 4.2f else 3f) * density
        headGlowPaint.color = withAlpha(accentColor, if (isDragging) 0.42f else 0.26f)
        canvas.drawCircle(headX.coerceIn(headR, w - headR), h / 2f, headR * 2.4f, headGlowPaint)
        headPaint.color = accentColor
        canvas.drawCircle(headX.coerceIn(headR, w - headR), h / 2f, headR, headPaint)

        // 拖动时顶部时间气泡
        if (isDragging) {
            val label = formatMs(progress.toLong())
            val tw = textPaint.measureText(label)
            val bw = tw + 16 * density
            val bh = 18 * density
            val bx = (headX - bw / 2f).coerceIn(0f, w - bw)
            val by = (h / 2f - headR - 4 * density).coerceAtLeast(0f) - bh
            bubbleRect.set(bx, by.coerceAtLeast(0f), bx + bw, by.coerceAtLeast(0f) + bh)
            bubblePaint.color = Color.argb(220, 20, 20, 24)
            canvas.drawRoundRect(bubbleRect, bh / 2f, bh / 2f, bubblePaint)
            bubbleStrokePaint.color = withAlpha(accentColor, 0.85f)
            canvas.drawRoundRect(bubbleRect, bh / 2f, bh / 2f, bubbleStrokePaint)
            textPaint.color = Color.WHITE
            val baseY = bubbleRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, bubbleRect.centerX(), baseY, textPaint)
        }
    }

    private fun drawMinimal(canvas: Canvas, w: Float, h: Float) {
        val d = density
        val cy = h * 0.70f
        val trackTh = 2.4f * d
        val pad = 8f * d
        val ratio = if (max > 0) progress.toFloat() / max else 0f
        val endX = pad + (w - 2 * pad) * ratio.coerceIn(0f, 1f)

        playedPaint.style = Paint.Style.FILL
        playedPaint.color = accentColor
        unplayedPaint.style = Paint.Style.FILL
        unplayedPaint.color = Color.argb(64, 255, 255, 255)
        rect.set(pad, cy - trackTh / 2f, w - pad, cy + trackTh / 2f)
        canvas.drawRoundRect(rect, trackTh, trackTh, unplayedPaint)
        if (endX > pad) {
            rect.set(pad, cy - trackTh / 2f, endX, cy + trackTh / 2f)
            canvas.drawRoundRect(rect, trackTh, trackTh, playedPaint)
        }

        // 白色圆点播放头 (拖动时略微放大 + 柔光)
        val r = (if (isDragging) 7.2f else 5.6f) * d
        val cx = endX.coerceIn(pad, w - pad)
        if (isDragging) {
            headGlowPaint.color = Color.argb(60, 255, 255, 255)
            canvas.drawCircle(cx, cy, r * 2f, headGlowPaint)
        }
        headPaint.color = Color.WHITE
        canvas.drawCircle(cx, cy, r, headPaint)

        if (isDragging) {
            val label = formatMs(progress.toLong())
            val tw = textPaint.measureText(label)
            val bw = tw + 18 * d
            val bh = 24 * d
            val bx = (cx - bw / 2f).coerceIn(0f, w - bw)
            val by = 2 * d
            bubbleRect.set(bx, by, bx + bw, by + bh)
            bubblePaint.color = Color.argb(225, 30, 31, 38)
            canvas.drawRoundRect(bubbleRect, bh / 2f, bh / 2f, bubblePaint)
            bubbleStrokePaint.color = Color.argb(70, 255, 255, 255)
            canvas.drawRoundRect(bubbleRect, bh / 2f, bh / 2f, bubbleStrokePaint)
            textPaint.color = Color.WHITE
            val baseY = bubbleRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, bubbleRect.centerX(), baseY, textPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                isDragging = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                updateFromTouch(event.x, false)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    // 超过 touchSlop 才更新 (避免轻点抖动)
                    if (abs(event.x - downX) > touchSlop || event.x == downX) updateFromTouch(event.x, false)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> {
                val wasDragging = isDragging
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                updateFromTouch(event.x, true)
                performClick()
                if (!wasDragging) invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun updateFromTouch(x: Float, notify: Boolean) {
        val ratio = (x / width.toFloat()).coerceIn(0f, 1f)
        progress = (ratio * max).roundToInt()
        if (notify) onSeekListener?.invoke(progress)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidate()
    }

    private fun formatMs(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }
}