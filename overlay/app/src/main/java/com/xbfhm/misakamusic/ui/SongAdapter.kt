package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.databinding.ItemSongBinding
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.player.PlayerEngine
import com.xbfhm.misakamusic.theme.ThemeManager

class SongAdapter(
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<SongAdapter.VH>() {

    private val items = mutableListOf<Song>()
    var currentIndex: Int = -1
    /** 正在播放的高亮色 (跟随全局配色) */
    private var accent: Int = ThemeManager.primary

    /**
     * 网易云歌单模式: true 时左侧显示序号 (隐藏封面)、右侧显示更多按钮,
     * 参考「我喜欢的音乐」官方列表布局。默认 false 保持封面卡片样式。
     */
    var showIndex: Boolean = false

    /**
     * 自定义副标题 (默认为「歌手 - 专辑」)。
     */
    var infoProvider: ((Song) -> String)? = null

    /** 长按回调 (位置), 例如本地歌单里「移出歌单」; 为空时弹出默认歌曲操作菜单 */
    var onLongClick: ((Int) -> Unit)? = null

    private val themeListener = ThemeManager.Listener { p, isFinal ->
        accent = p.primary
        if (isFinal) notifyDataSetChanged()
    }

    init {
        ThemeManager.addListener(themeListener)
    }

    fun submit(list: List<Song>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        val playing = position == currentIndex
        val ctx = holder.binding.root.context

        holder.binding.tvName.text = s.name
        holder.binding.tvName.setTextColor(
            if (playing) accent else ContextCompat.getColor(ctx, R.color.namida_text_primary)
        )
        if (showIndex) {
            holder.binding.tvIndex.visibility = View.VISIBLE
            holder.binding.tvIndex.text = (position + 1).toString()
            holder.binding.tvIndex.setTextColor(if (playing) accent else android.graphics.Color.parseColor("#B3FFFFFF"))
            holder.binding.cover.visibility = View.GONE
            holder.binding.tvDur.visibility = View.GONE
            holder.binding.btnMore.visibility = View.VISIBLE
            holder.binding.btnMore.setOnClickListener {
                (ctx as? Activity)?.let { act -> showDefaultMenu(act, s) }
            }
        } else {
            holder.binding.tvIndex.visibility = View.GONE
            holder.binding.cover.visibility = View.VISIBLE
            holder.binding.tvDur.visibility = View.VISIBLE
            holder.binding.btnMore.visibility = View.GONE
        }
        holder.binding.tvInfo.text = infoProvider?.invoke(s)
            ?: listOf(s.artists, s.album).filter { it.isNotBlank() }.joinToString(" - ")
        holder.binding.tvVip.visibility = if (s.fee > 0) View.VISIBLE else View.GONE
        holder.binding.tvDur.text = formatMs(s.duration)
        if (holder.binding.cover.visibility == View.VISIBLE) {
            Glide.with(holder.binding.cover)
                .load(s.cover)
                .placeholder(R.drawable.ic_music_note)
                .error(R.drawable.ic_music_note)
                .into(holder.binding.cover)
        }

        UiFx.attachPressFeedback(holder.binding.root)
        holder.binding.root.setOnClickListener { onClick(position) }
        holder.binding.root.setOnLongClickListener {
            val cb = onLongClick
            if (cb != null) {
                cb(position)
            } else {
                (ctx as? Activity)?.let { act -> showDefaultMenu(act, s) }
            }
            true
        }
    }

    /** 通用歌曲操作菜单 (下一首播放 / 加入歌单), 毛玻璃质感 */
    private fun showDefaultMenu(act: Activity, song: Song) {
        val options = listOf("下一首播放", "加入歌单")
        GlassDialogs.options(act, song.name, options, subtitle = song.artists) { idx ->
            when (idx) {
                0 -> PlayerEngine.playNextInQueue(song)
                1 -> PlaylistPicker.show(act, song)
            }
        }
    }

    fun coverTransitionName(position: Int): String = "song_cover_$position"

    private fun formatMs(ms: Long): String {
        if (ms <= 0) return "--:--"
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    class VH(val binding: ItemSongBinding) : RecyclerView.ViewHolder(binding.root)
}