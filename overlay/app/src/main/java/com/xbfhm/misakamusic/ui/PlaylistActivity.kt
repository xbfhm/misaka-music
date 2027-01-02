package com.xbfhm.misakamusic.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.data.LocalPlaylistStore
import com.xbfhm.misakamusic.databinding.ActivityPlaylistBinding
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.net.NeteaseApi
import com.xbfhm.misakamusic.player.PlayMode
import com.xbfhm.misakamusic.player.PlayerEngine
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 歌单详情页 (借鉴网易云「我喜欢的音乐」截图):
 * 顶部封面模糊氛围 + 红色圆播放键「播放全部 + 首数」+ 序号歌曲列表 (VIP 小标签) + 悬浮毛玻璃迷你条。
 * 加载失败提供明确重试入口, 不再只弹一下 Toast 留白屏。
 */
class PlaylistActivity : BaseActivity() {

    override fun tintSystemBars(): Boolean = false

    companion object {
        const val EXTRA_ID = "playlist_id"
        const val EXTRA_NAME = "playlist_name"
        const val EXTRA_LOCAL = "playlist_local"
    }

    private lateinit var binding: ActivityPlaylistBinding
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var adapter: SongAdapter
    private var playlistId = 0L
    private var playlistName = ""
    private var isLocal = false
    private var songs: List<Song> = emptyList()
    private var loadJob: Job? = null
    private var lastFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.parseColor("#0A0B10")

        binding = ActivityPlaylistBinding.inflate(layoutInflater)
        setContentView(binding.root)
        bindTheme()

        playlistId = intent.getLongExtra(EXTRA_ID, 0)
        playlistName = intent.getStringExtra(EXTRA_NAME) ?: getString(R.string.play_all)
        isLocal = intent.getBooleanExtra(EXTRA_LOCAL, false) || playlistId < 0
        binding.tvTitle.text = playlistName
        binding.tvPlMeta.text = if (isLocal) "本地歌单" else "网易云歌单"
        binding.tvCount.text = ""

        ViewCompat.setOnApplyWindowInsetsListener(binding.topBar) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.updatePadding(top = top + 8)
            insets
        }

        adapter = SongAdapter { index -> playSong(index) }
        adapter.showIndex = true
        adapter.onLongClick = if (isLocal) ({ index -> onSongLongPress(index) }) else null
        binding.rvSongs.layoutManager = LinearLayoutManager(this)
        binding.rvSongs.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnPlayAll.setOnClickListener {
            if (songs.isNotEmpty()) playFromQueue(0, PlayerEngine.mode == PlayMode.SHUFFLE)
            else toast(getString(R.string.playlist_empty))
        }
        binding.btnShuffle.setOnClickListener {
            if (songs.isEmpty()) {
                toast(getString(R.string.playlist_empty))
                return@setOnClickListener
            }
            PlayerEngine.setPlayMode(PlayMode.SHUFFLE)
            playFromQueue((Math.random() * songs.size).toInt(), false)
        }
        binding.tvEmpty.setOnClickListener {
            if (lastFailed) loadTracks()
        }

        loadTracks()
    }

    override fun onResume() {
        super.onResume()
        if (isLocal) loadTracks()
        updateHighlight()
    }

    private fun loadTracks() {
        if (isLocal) {
            val list = LocalPlaylistStore.get(playlistId)?.songs ?: emptyList()
            songs = list
            adapter.submit(list)
            binding.tvCount.text = "${list.size}首"
            binding.tvPlMeta.text = "本地歌单"
            emptyCheck(false)
            updateHighlight()
            return
        }
        val appCtx = applicationContext
        lastFailed = false
        binding.tvEmpty.visibility = View.GONE
        binding.tvPlMeta.text = "正在加载歌单…"
        loadJob?.cancel()
        loadJob = scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { NeteaseApi.playlistTracks(appCtx, playlistId) }
            }
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { list ->
                songs = list
                adapter.submit(list)
                binding.tvCount.text = "${list.size}首"
                binding.tvPlMeta.text = "共 ${list.size} 首歌曲"
                list.firstOrNull()?.cover?.takeIf { it.isNotBlank() }?.let {
                    CoverBackdrop.loadBlurred(binding.bgHeaderCover, it, radius = 42f)
                }
                emptyCheck(false)
                updateHighlight()
            }.onFailure { e ->
                Logger.error("Playlist", "歌单加载失败 id=$playlistId", e)
                lastFailed = true
                binding.tvPlMeta.text = "加载失败"
                binding.tvEmpty.text = "歌单加载失败，点击重试"
                binding.tvEmpty.visibility = View.VISIBLE
            }
        }
    }

    private fun emptyCheck(failed: Boolean) {
        lastFailed = failed
        if (songs.isEmpty()) {
            binding.tvEmpty.text = if (isLocal) "歌单还是空的，去歌曲菜单「加入歌单」添加吧" else getString(R.string.playlist_empty)
            binding.tvEmpty.visibility = View.VISIBLE
        } else {
            binding.tvEmpty.visibility = View.GONE
        }
    }

    /** 本地歌单里长按一首歌 -> 移除 (其他歌单走 SongAdapter 默认菜单) */
    fun onSongLongPress(index: Int) {
        if (!isLocal || index !in songs.indices) return
        val song = songs[index]
        GlassDialogs.options(this, song.name, listOf("从歌单移除", "下一首播放"), subtitle = song.artists) { which ->
            if (which == 0) {
                LocalPlaylistStore.removeSong(playlistId, song.id)
                loadTracks()
                toast(getString(R.string.pl_removed))
            } else {
                PlayerEngine.playNextInQueue(song)
            }
        }
    }

    private fun playSong(index: Int) {
        playFromQueue(index)
    }

    private fun playFromQueue(startIndex: Int, randomStart: Boolean = false) {
        PlayerEngine.setPlaylist(playlistId, songs, startIndex, randomStart)
        PlayerEngine.queueSourceName = playlistName
        adapter.currentIndex = PlayerEngine.currentIndex
        adapter.notifyDataSetChanged()
        openPageUp(Intent(this, PlayerActivity::class.java), singleTop = true)
    }

    private fun updateHighlight() {
        adapter.currentIndex = if (PlayerEngine.queueTag == playlistId) PlayerEngine.currentIndex else -1
        adapter.notifyDataSetChanged()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        loadJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}