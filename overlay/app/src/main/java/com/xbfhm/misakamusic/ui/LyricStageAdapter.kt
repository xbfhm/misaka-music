package com.xbfhm.misakamusic.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.xbfhm.misakamusic.model.LyricLine

/**
 * 内嵌歌词列表:
 * 居中排列 + 当前行白色加粗大字 + 下方较小翻译 + 上下半透明灰阶。
 * 若设置 onStageTap: 单击歌词切回唱片舞台, 长按该行跳转到该句。
 * translationMode: 0=双语, 1=仅原文, 2=仅翻译。
 */
class LyricStageAdapter(
    private val lines: MutableList<LyricLine>,
    private val onSeek: (LyricLine) -> Unit,
    private val onLongPress: () -> Unit
) : RecyclerView.Adapter<LyricStageAdapter.VH>() {

    /** 设置后: 单击任意歌词切回唱片舞台; 长按该行才执行 onSeek 跳句 */
    var onStageTap: (() -> Unit)? = null

    var currentIndex: Int = -1
    var translationMode: Int = 0

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((16 * resources.displayMetrics.density).toInt(), (14 * resources.displayMetrics.density).toInt(), (16 * resources.displayMetrics.density).toInt(), (14 * resources.displayMetrics.density).toInt())
        }
        val main = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(android.graphics.Color.parseColor("#6EFFFFFF"))
            setLineSpacing(4f, 1.0f)
        }
        val trans = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(android.graphics.Color.parseColor("#99FFFFFF"))
            setLineSpacing(3f, 1.0f)
            setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        row.addView(main)
        row.addView(trans)
        return VH(row, main, trans)
    }

    override fun getItemCount(): Int = lines.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val line = lines[position]
        val cur = position == currentIndex
        val dist = if (currentIndex < 0) 0 else kotlin.math.abs(position - currentIndex)
        holder.main.textSize = when {
            translationMode == 2 -> if (cur) 22f else 16.5f
            cur -> 21.5f
            else -> 16.5f
        }
        holder.main.setTypeface(Typeface.DEFAULT, if (cur) Typeface.BOLD else Typeface.NORMAL)
        // 非当前行统一用纯白文字 + 按「离当前行的距离」衰减整行 alpha:
        // 主歌词清晰聚焦, 上下行像涟漪一样逐级变淡, 配合容器边缘 alpha 渐隐自然融入底部进度条区域
        holder.main.setTextColor(android.graphics.Color.WHITE)

        when (translationMode) {
            1 -> {
                holder.main.text = line.text
                holder.trans.visibility = android.view.View.GONE
            }
            2 -> {
                holder.main.text = line.translation.ifBlank { line.text }
                holder.trans.visibility = android.view.View.GONE
            }
            else -> {
                holder.main.text = line.text
                if (line.translation.isNotBlank()) {
                    holder.trans.visibility = android.view.View.VISIBLE
                    holder.trans.text = line.translation
                    holder.trans.textSize = if (cur) 14f else 12.5f
                    holder.trans.setTextColor(if (cur) android.graphics.Color.parseColor("#E6FFFFFF") else android.graphics.Color.parseColor("#BFFFFFFF"))
                } else {
                    holder.trans.visibility = android.view.View.GONE
                }
            }
        }

        holder.row.alpha = when {
            cur -> 1f
            translationMode == 2 && line.translation.isBlank() -> 0.22f
            dist == 1 -> 0.66f
            dist == 2 -> 0.46f
            dist == 3 -> 0.34f
            else -> 0.24f
        }
        holder.row.setOnClickListener {
            val cb = onStageTap
            if (cb != null) cb() else onSeek(line)
        }
        holder.row.setOnLongClickListener {
            if (onStageTap != null) onSeek(line) else onLongPress()
            true
        }
    }

    class VH(val row: LinearLayout, val main: TextView, val trans: TextView) : RecyclerView.ViewHolder(row)
}
