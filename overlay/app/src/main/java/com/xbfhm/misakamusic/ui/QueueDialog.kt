package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.player.PlayerEngine

/** 播放队列弹窗 (毛玻璃 / 通透质感, 点击跳播, 右侧删除, 当前播放高亮) */
object QueueDialog {

    fun show(activity: Activity) {
        if (!PlayerEngine.hasQueue()) return
        fun dp(v: Float) = (v * activity.resources.displayMetrics.density + 0.5f).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(14f))
        }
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
        lateinit var dlg: android.app.Dialog
        header.addView(TextView(activity).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.parseColor("#CCFFFFFF"))
            setPadding(dp(10f), dp(4f), dp(4f), dp(4f))
            setOnClickListener { dlg.dismiss() }
        })
        root.addView(header)

        val tvSub = TextView(activity).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#A6FFFFFF"))
            setPadding(0, dp(4f), 0, dp(8f))
        }
        root.addView(tvSub)

        val rv = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        root.addView(rv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(340f)))

        fun refreshTexts() {
            val q = PlayerEngine.queue()
            tvTitle.text = "当前播放队列 (${q.size})"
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
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val sub = TextView(activity).apply {
                    textSize = 11f
                    setTextColor(Color.parseColor("#A6FFFFFF"))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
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
                    cornerRadius = 14f * activity.resources.displayMetrics.density
                    setColor(Color.parseColor("#2EFF6B8B"))
                } else null
                holder.row.setOnClickListener {
                    val p = holder.bindingAdapterPosition
                    if (p in PlayerEngine.queue().indices) {
                        PlayerEngine.playAt(p)
                        dlg.dismiss()
                    }
                }
                holder.del.setOnClickListener {
                    val p = holder.bindingAdapterPosition
                    if (p !in PlayerEngine.queue().indices) return@setOnClickListener
                    if (PlayerEngine.queue().size == 1) {
                        PlayerEngine.removeQueueItem(p)
                        refreshTexts()
                        dlg.dismiss()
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
            if (dlg.isShowing) {
                refreshTexts()
                adapter.notifyDataSetChanged()
            }
        }
        dlg = GlassDialogs.create(activity, root, maxWidthDp = 420)
        dlg.setOnDismissListener { PlayerEngine.onQueueChanged = null }
        dlg.show()
        // 初始滚动到当前播放曲
        rv.post {
            val cur = PlayerEngine.currentIndex
            if (cur > 2) rv.scrollToPosition(cur - 2)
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