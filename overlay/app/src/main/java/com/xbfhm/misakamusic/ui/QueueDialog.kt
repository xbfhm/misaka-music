package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.player.PlayerEngine

/**
 * 播放列表 (当前播放队列) —— 毛玻璃底部抽屉 (v4.6 过渡升级):
 *
 * 旧版是居中弹窗，和播放页之间是「硬切」；
 * 现在改为贴底抽屉：
 *  - 打开: 抽屉从底部弹性滑入 (360ms, Decelerate) + 淡入,
 *          同时背后的播放页整体缩小/压暗 (scale 0.92 + alpha 0.72), 形成前后景纵深过渡;
 *  - 关闭: 抽屉加速下滑收起, 播放页同步放大回弹, 点击歌曲跳播时也是「先收起再落到播放页」,
 *          不再出现弹窗瞬间消失的突兀感;
 *  - 顶部带拖拽指示条 + 28dp 大圆角上边缘 + 1dp 高光描边 + Android 12+ 真背景模糊,
 *    和播放页的毛玻璃语言保持一致。
 */
object QueueDialog {

    fun show(activity: Activity, playerContent: View? = null) {
        if (!PlayerEngine.hasQueue()) return
        // 传入播放页内容容器做纵深缩放; 未显式传入时自动查找 (仅玩家页存在该 id)
        val depthTarget: View? = playerContent ?: run {
            if (activity is PlayerActivity) activity.findViewById<View?>(R.id.contentRoot) else null
        }
        val density = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * density + 0.5f).toInt()
        val screenH = activity.resources.displayMetrics.heightPixels

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(10f), dp(20f), dp(16f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    28f * density, 28f * density, 28f * density, 28f * density,
                    0f, 0f, 0f, 0f
                )
                setColor(Color.parseColor("#F21B1D25"))
                setStroke(maxOf(1, dp(1f)), Color.parseColor("#33FFFFFF"))
            }
            clipToOutline = false
        }
        // 底部手势条留白
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(dp(20f), dp(10f), dp(20f), dp(16f) + bottom)
            insets
        }

        // 拖拽指示条
        root.addView(View(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2f).toFloat()
                setColor(Color.parseColor("#4DFFFFFF"))
            }
        }, LinearLayout.LayoutParams(dp(38f), dp(4f)).also {
            it.gravity = Gravity.CENTER_HORIZONTAL
            it.bottomMargin = dp(10f)
        })

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(activity).apply {
            textSize = 17f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(Color.WHITE)
        }
        header.addView(tvTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val rv = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        root.addView(rv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            minOf(dp(420f), (screenH * 0.58f).toInt())
        ))

        lateinit var dialog: Dialog
        var closing = false

        fun depthIn() {
            val v = depthTarget ?: return
            v.animate().cancel()
            v.animate()
                .scaleX(0.92f).scaleY(0.92f).alpha(0.72f)
                .setDuration(360)
                .setInterpolator(DecelerateInterpolator(1.4f))
                .start()
        }

        fun depthOut() {
            val v = depthTarget ?: return
            v.animate().cancel()
            v.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(280)
                .setInterpolator(DecelerateInterpolator(1.4f))
                .start()
        }

        fun close() {
            if (closing) return
            closing = true
            depthOut()
            root.animate().cancel()
            root.animate()
                .translationY(root.height.coerceAtLeast(dp(240f)).toFloat() + dp(40f))
                .alpha(0.4f)
                .setDuration(240)
                .setInterpolator(AccelerateInterpolator(1.6f))
                .withEndAction { runCatching { dialog.dismiss() } }
                .start()
        }

        val closeBtn = TextView(activity).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setPadding(dp(10f), dp(4f), dp(4f), dp(4f))
            setOnClickListener { close() }
        }
        header.addView(closeBtn)
        root.addView(header)

        val tvSub = TextView(activity).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#A6FFFFFF"))
            setPadding(0, dp(4f), 0, dp(8f))
        }
        root.addView(tvSub)

        fun refreshTexts() {
            val q = PlayerEngine.queue()
            tvTitle.text = "播放列表 (${q.size})"
            tvSub.text = "当前模式：${PlayerEngine.playModeLabel()} · 点击歌曲立即播放"
        }

        val adapter = object : RecyclerView.Adapter<VH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val lp = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    lp.topMargin = dp(4f)
                    layoutParams = lp
                    setPadding(dp(10f), dp(8f), dp(6f), dp(8f))
                    minimumHeight = dp(54f)
                }
                val idx = TextView(activity).apply {
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#99FFFFFF"))
                }
                row.addView(idx, LinearLayout.LayoutParams(dp(26f), LinearLayout.LayoutParams.WRAP_CONTENT))
                val col = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8f), 0, dp(8f), 0)
                }
                val name = TextView(activity).apply {
                    textSize = 14f
                    setTypeface(Typeface.DEFAULT_BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sub = TextView(activity).apply {
                    textSize = 11f
                    setTextColor(Color.parseColor("#A6FFFFFF"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(3f), 0, 0)
                }
                col.addView(name)
                col.addView(sub)
                row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                val del = TextView(activity).apply {
                    text = "−"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#B3FFFFFF"))
                    setBackgroundResource(R.drawable.bg_glass_pill_clean)
                }
                row.addView(del, LinearLayout.LayoutParams(dp(32f), dp(32f)))
                return VH(row, idx, name, sub, del, row)
            }

            override fun getItemCount(): Int = PlayerEngine.queue().size

            override fun onBindViewHolder(holder: VH, position: Int) {
                val q = PlayerEngine.queue()
                if (position !in q.indices) return
                val s: Song = q[position]
                val cur = position == PlayerEngine.currentIndex
                holder.idx.text = if (cur) "▸" else (position + 1).toString()
                holder.name.text = s.name
                holder.name.setTextColor(if (cur) Color.parseColor("#FF6B8B") else Color.WHITE)
                holder.sub.text = s.artists
                holder.root.background = if (cur) GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(Color.parseColor("#2EFF6B8B"))
                } else null
                holder.row.setOnClickListener {
                    val p = holder.bindingAdapterPosition
                    if (p in PlayerEngine.queue().indices) {
                        PlayerEngine.playAt(p)
                        close()
                    }
                }
                holder.del.setOnClickListener {
                    val p = holder.bindingAdapterPosition
                    if (p !in PlayerEngine.queue().indices) return@setOnClickListener
                    if (PlayerEngine.queue().size == 1) {
                        PlayerEngine.removeQueueItem(p)
                        refreshTexts()
                        close()
                        return@setOnClickListener
                    }
                    PlayerEngine.removeQueueItem(p)
                    refreshTexts()
                    notifyDataSetChanged()
                }
            }
        }
        rv.adapter = adapter
        refreshTexts()
        PlayerEngine.onQueueChanged = {
            if (dialog.isShowing) {
                refreshTexts()
                adapter.notifyDataSetChanged()
            }
        }
        dialog = object : Dialog(activity, R.style.GlassDialogStyle) {
            override fun cancel() {
                close()
            }
        }
        dialog.setOnDismissListener {
            PlayerEngine.onQueueChanged = null
            depthTarget?.let { v ->
                if (!closing) {
                    v.animate().cancel()
                    v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f
                }
            }
        }
        root.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setContentView(root)
        dialog.window?.let { w ->
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            val lp = w.attributes
            lp.gravity = Gravity.BOTTOM
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            lp.windowAnimations = 0
            lp.dimAmount = 0.55f
            w.attributes = lp
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setDimAmount(0.55f)
            enableBlur(w)
        }

        // 入场: 播放页先开始缩小压暗, 抽屉随后从底部滑入盖上来
        depthIn()
        root.translationY = screenH * 0.55f
        root.alpha = 0.2f
        dialog.show()
        root.post {
            root.animate()
                .translationY(0f).alpha(1f)
                .setDuration(360)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
        // 初始滚动到当前播放曲
        rv.post {
            val cur = PlayerEngine.currentIndex
            if (cur > 2) rv.scrollToPosition(cur - 2)
        }
    }

    /** Android 12+ 窗口真模糊后景 (与 GlassDialogs 同一套参数) */
    private fun enableBlur(window: android.view.Window?) {
        if (window == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        runCatching {
            val lp = window.attributes
            lp.blurBehindRadius = 24
            window.attributes = lp
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        }
    }

    private class VH(
        val root: LinearLayout,
        val idx: TextView,
        val name: TextView,
        val sub: TextView,
        val del: TextView,
        val row: View
    ) : RecyclerView.ViewHolder(root)
}
