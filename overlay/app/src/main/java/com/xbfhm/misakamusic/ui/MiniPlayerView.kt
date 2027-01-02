package com.xbfhm.misakamusic.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.bumptech.glide.Glide
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.databinding.ViewMiniPlayerBinding
import com.xbfhm.misakamusic.player.PlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 网易云风格悬浮毛玻璃迷你播放条:
 * 圆角胶囊 + 封面模糊底图 + 圆形封面 + 「歌名 - 歌手」 + 环形进度播放键 + 播放队列入口。
 */
class MiniPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val binding: ViewMiniPlayerBinding
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var ticker: Job? = null
    private var lastCoverUrl: String? = null

    init {
        binding = ViewMiniPlayerBinding.inflate(LayoutInflater.from(context), this, true)

        // 胶囊圆角裁剪 (模糊背景不外溢)
        val radiusPx = 31f * resources.displayMetrics.density
        binding.pillBox.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
        binding.pillBox.clipToOutline = true

        val toggle: () -> Unit = {
            PlayerEngine.togglePlayPause()
            refresh()
        }
        binding.btnPlay.setOnClickListener { toggle() }
        binding.playBox.setOnClickListener { toggle() }
        binding.btnQueue.setOnClickListener {
            (context as? Activity)?.let { QueueDialog.show(it) }
        }
        setOnClickListener {
            val act = context as? Activity
            act?.startActivity(Intent(act, PlayerActivity::class.java))
            act?.overridePendingTransition(R.anim.slide_in_bottom, R.anim.slide_out_bottom)
        }

        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startTicker()
        refresh()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        ticker?.cancel()
        scope.cancel()
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                delay(500)
                refresh()
            }
        }
    }

    private fun refresh() {
        val song = PlayerEngine.currentSong()
        if (song == null) {
            if (visibility == View.VISIBLE) UiFx.slideOutBottom(this) else visibility = View.GONE
            return
        }
        if (visibility != View.VISIBLE) {
            UiFx.slideInBottom(this)
        }
        binding.title.text = "${song.name} - ${song.artists}"
        if (song.cover != lastCoverUrl) {
            lastCoverUrl = song.cover
            Glide.with(context)
                .load(song.cover)
                .placeholder(R.drawable.ic_music_note)
                .error(R.drawable.ic_music_note)
                .into(binding.cover)
            if (song.cover.isNotBlank()) {
                CoverBackdrop.loadMiniBarBg(binding.bgMiniBlur, song.cover, radius = 18f)
            }
        }
        val playing = PlayerEngine.isPlaying()
        binding.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        binding.btnPlay.setColorFilter(
            android.graphics.Color.WHITE
        )
        val dur = PlayerEngine.player.duration.takeIf { it > 0 } ?: song.duration
        val pos = PlayerEngine.player.currentPosition.coerceAtLeast(0L)
        binding.ring.progress = if (dur > 0) pos.toFloat() / dur else 0f
    }
}