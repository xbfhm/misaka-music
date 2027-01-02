package com.xbfhm.misakamusic.ui

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.xbfhm.misakamusic.R
import com.xbfhm.misakamusic.databinding.ActivityPlayerBinding
import com.xbfhm.misakamusic.model.LyricLine
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.net.NeteaseApi
import com.xbfhm.misakamusic.net.Session
import com.xbfhm.misakamusic.player.PlayMode
import com.xbfhm.misakamusic.player.PlayerEngine
import com.xbfhm.misakamusic.theme.ThemeManager
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 简洁毛玻璃播放器:
 * - 深色高斯模糊封面背景 + 低透明环境光晕;
 * - 中部双舞台交叉缩放淡入淡出切换: 旋转黑胶唱片 <-> 居中歌词 (支持原文/双语/纯翻译);
 * - 舞台手势: 点唱片舞台看歌词, 点歌词回唱片, 长按歌词跳转到该句, 左右滑动也可切换;
 * - 歌词上下用纯黑透明渐隐遮罩平滑衔接上下区域, 无生硬灰条;
 * - 精简按钮: 去掉「看歌词」胶囊与顶部/信息区冗余图标, 底部只保留一颗毛玻璃「更多」胶囊。
 */
class PlayerActivity : BaseActivity() {

    override fun tintSystemBars(): Boolean = false

    companion object {
        const val EXTRA_OPEN_LYRIC = "open_lyric"
        const val EXTRA_COVER_TRANSITION = "cover_transition"
    }

    private lateinit var binding: ActivityPlayerBinding
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var ticker: Job? = null

    private var showingLyrics = false
    private var lyricMode = 0
    private var lrcOffset = 0L
    private val lyricLines = mutableListOf<LyricLine>()
    private lateinit var lyricAdapter: LyricStageAdapter
    private lateinit var lyricLm: LinearLayoutManager
    private var loadedLyricSongId = -1L
    private var lyricLoadingId = -1L
    private var lastLyricIdx = -1
    private var manualLyricScrollUntil = 0L

    private var draggingSeek = false
    private var vinylAnimator: ObjectAnimator? = null
    private var resumed = false
    private var lastSyncToastAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backAnimIn = R.anim.slide_out_bottom
        backAnimOut = R.anim.slide_out_bottom
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#050608")
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            binding.contentRoot.updatePadding(top = top + 4, bottom = bottom + 6)
            insets
        }

        if (!PlayerEngine.hasQueue()) {
            finish()
            return
        }

        lyricMode = getSharedPreferences("player_prefs", MODE_PRIVATE).getInt("lyric_mode", 0).coerceIn(0, 2)
        binding.waveSeek.minimalMode = true
        binding.waveSeek.accentColor = Color.WHITE

        lyricAdapter = LyricStageAdapter(
            lyricLines,
            onSeek = { line ->
                PlayerEngine.seekTo((line.timeMs + lrcOffset).coerceAtLeast(0L))
                lastLyricIdx = -1
            },
            onLongPress = { showLyricCalibrate() }
        )
        lyricAdapter.onStageTap = { setLyricStage(false) }
        lyricLm = LinearLayoutManager(this)
        binding.rvLyric.layoutManager = lyricLm
        binding.rvLyric.adapter = lyricAdapter
        binding.rvLyric.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
                    manualLyricScrollUntil = System.currentTimeMillis() + 6000
                }
            }
        })

        binding.waveSeek.onSeekListener = { ms ->
            draggingSeek = false
            PlayerEngine.seekTo(ms.toLong())
            lastLyricIdx = -1
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnQuality.setOnClickListener {
            QualityDialogs.show(this) { renderQuality() }
        }
        binding.btnMode.setOnClickListener {
            PlayerEngine.toggleMode()
            updateModeIcon()
            toast(PlayerEngine.playModeLabel())
        }
        binding.btnPrev.setOnClickListener { PlayerEngine.prev() }
        binding.btnNext.setOnClickListener { PlayerEngine.next() }
        binding.btnPlay.setOnClickListener {
            PlayerEngine.togglePlayPause()
            updatePlayBtn()
        }
        binding.btnQueue.setOnClickListener { QueueDialog.show(this) }
        binding.btnFav.setOnClickListener { onFavClick() }

        // 舞台切换: 点唱片舞台任意位置进歌词; 点歌词(歌词行由 adapter 回调 / 空白处由 RecyclerView 回调)回唱片
        binding.coverStage.setOnClickListener { setLyricStage(true) }
        binding.rvLyric.setOnClickListener { setLyricStage(false) }
        binding.lyricStage.setOnClickListener { setLyricStage(false) }
        binding.btnMore.setOnClickListener { showMoreMenu() }

        // 黑胶舞台左右滑动切换歌词 (网易云手势习惯)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = false
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = (e2?.x ?: 0f) - (e1?.x ?: 0f)
                if (Math.abs(dx) > 90f && Math.abs(vx) > 500f && Math.abs(dx) > Math.abs((e2?.y ?: 0f) - (e1?.y ?: 0f))) {
                    setLyricStage(!showingLyrics)
                    return true
                }
                return false
            }
        })
        binding.stageFrame.setOnTouchListener { v, ev ->
            gd.onTouchEvent(ev)
            false
        }

        updateModeIcon()
        renderSong(PlayerEngine.currentSong())
        updatePlayBtn()
        ensureLikedLoaded()
        setLyricStage(intent.getBooleanExtra(EXTRA_OPEN_LYRIC, false), animate = false)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent?.getBooleanExtra(EXTRA_OPEN_LYRIC, false) == true) {
            setLyricStage(true)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        PlayerEngine.listener = { s -> runOnUiThread { renderSong(s) } }
        PlayerEngine.onPlayState = { runOnUiThread { updatePlayBtn() } }
        PlayerEngine.onQualityResolved = { runOnUiThread { renderQuality() } }
        PlayerEngine.onScrobbleResult = { ok, msg ->
            runOnUiThread {
                if (!ok && System.currentTimeMillis() - lastSyncToastAt > 600000) {
                    lastSyncToastAt = System.currentTimeMillis()
                    toast(msg)
                }
            }
        }
        renderSong(PlayerEngine.currentSong())
        renderQuality()
        updatePlayBtn()
        updateTimerLabel()
        syncVinylAnim()
        startTicker()
    }

    override fun onPause() {
        resumed = false
        PlayerEngine.listener = null
        PlayerEngine.onPlayState = null
        PlayerEngine.onQualityResolved = null
        PlayerEngine.onScrobbleResult = null
        ticker?.cancel()
        syncVinylAnim()
        super.onPause()
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(250)
                val pos = PlayerEngine.player.currentPosition
                val dur = PlayerEngine.player.duration.takeIf { it > 0 }
                    ?: PlayerEngine.currentSong()?.duration ?: 0L
                if (!binding.waveSeek.isDragging) {
                    binding.waveSeek.progress = pos.toInt().coerceAtLeast(0)
                    binding.tvCur.text = formatMs(pos)
                }
                binding.waveSeek.max = dur.toInt().coerceAtLeast(1)
                binding.tvDur.text = formatMs(dur)
                updateTimerLabel()
                if (showingLyrics) updateLyricHighlight(pos)
            }
        }
    }

    // ---------------- 舞台切换与黑胶旋转 ----------------

    private fun setLyricStage(show: Boolean, animate: Boolean = true) {
        if (showingLyrics == show && animate) return
        showingLyrics = show
        val inView = if (show) binding.lyricStage else binding.coverStage
        val outView = if (show) binding.coverStage else binding.lyricStage
        if (!animate) {
            outView.visibility = View.GONE
            outView.alpha = 1f
            outView.scaleX = 1f
            outView.scaleY = 1f
            outView.translationY = 0f
            inView.visibility = View.VISIBLE
            inView.alpha = 1f
            inView.scaleX = 1f
            inView.scaleY = 1f
            inView.translationY = 0f
            binding.bgCover.animate().alpha(0.42f).setDuration(1).start()
            binding.bottomBridge.animate().cancel()
            binding.bottomBridge.alpha = if (show) 1f else 0.72f
        } else {
            // 舞台交叉过渡: 唱片缩小淡出 + 歌词上浮放大淡入 (反向同理), 不再生硬闪切
            outView.animate().cancel()
            inView.animate().cancel()
            outView.animate()
                .alpha(0f)
                .scaleX(if (show) 0.86f else 1.05f)
                .scaleY(if (show) 0.86f else 1.05f)
                .translationY(if (show) -28.dpFloat() else 24.dpFloat())
                .setDuration(260L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                .withEndAction {
                    outView.visibility = View.GONE
                    outView.scaleX = 1f
                    outView.scaleY = 1f
                    outView.translationY = 0f
                    outView.alpha = 1f
                }
                .start()

            inView.visibility = View.VISIBLE
            inView.alpha = 0f
            inView.scaleX = if (show) 1.05f else 0.88f
            inView.scaleY = if (show) 1.05f else 0.88f
            inView.translationY = if (show) 36.dpFloat() else -20.dpFloat()
            inView.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .setDuration(420L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
                .start()

            // 歌词舞台背景略压暗一点聚焦歌词, 切回唱片恢复通透模糊
            binding.bgCover.animate().alpha(if (show) 0.26f else 0.42f).setDuration(360L).start()
            // 底部共用底衬与封面模糊同步平滑呼吸: 歌词态更明显承托歌词尾迹, 唱片态退淡保持通透
            binding.bottomBridge.animate().cancel()
            binding.bottomBridge.animate().alpha(if (show) 1f else 0.72f).setDuration(360L).start()
        }
        if (show) {
            needInitialLyricCenter = true
            binding.rvLyric.post { updateLyricHighlight(PlayerEngine.player.currentPosition, forceCenter = true) }
        }
        syncVinylAnim()
    }

    private fun Number.dpFloat(): Float = this.toFloat() * resources.displayMetrics.density

    private fun syncVinylAnim() {
        val shouldRun = resumed && !showingLyrics && PlayerEngine.isPlaying()
        val anim = vinylAnimator
        if (shouldRun) {
            if (anim == null) {
                vinylAnimator = ObjectAnimator.ofFloat(binding.vinylRotateGroup, "rotation", 0f, 360f).apply {
                    duration = 20000L
                    interpolator = LinearInterpolator()
                    repeatCount = ObjectAnimator.INFINITE
                    start()
                }
            } else if (anim.isPaused) {
                anim.resume()
            } else if (!anim.isRunning) {
                anim.start()
            }
        } else if (anim != null && anim.isRunning && !anim.isPaused) {
            anim.pause()
        }
    }

    // ---------------- 渲染 ----------------

    private fun renderSong(song: Song?) {
        val playing = PlayerEngine.isPlaying()
        syncVinylAnim()
        updatePlayBtn()
        if (song == null) {
            binding.tvName.text = "暂无播放"
            binding.tvArtist.text = ""
            return
        }
        binding.tvName.text = song.name
        binding.tvArtist.text = "${song.artists}  ›"
        binding.tvVip.visibility = if (song.fee > 0) View.VISIBLE else View.GONE
        binding.tvDur.text = formatMs(song.duration)
        binding.waveSeek.max = song.duration.toInt().coerceAtLeast(1)
        binding.waveSeek.setWaveform(song.id)
        binding.tvHeaderTitle.text = PlayerEngine.queueSourceName.ifBlank { "正在播放" }

        Glide.with(this)
            .load(song.cover)
            .placeholder(R.drawable.ic_music_note)
            .error(R.drawable.ic_music_note)
            .into(binding.cover)

        CoverBackdrop.loadBlurred(binding.bgCover, song.cover, radius = 52f)
        binding.bgCover.scaleX = 1.15f
        binding.bgCover.scaleY = 1.15f

        ThemeManager.applyCover(this, song.cover)
        updateFavIcon(song)
        renderQuality()

        if (song.id != loadedLyricSongId && song.id != lyricLoadingId) {
            loadLyric(song)
        }
    }

    private fun renderQuality() {
        binding.tvQuality.text = QualityDialogs.nowPlayingText(this)
    }

    private fun updatePlayBtn() {
        val playing = PlayerEngine.isPlaying()
        binding.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        syncVinylAnim()
    }

    private fun updateModeIcon() {
        val icon = when (PlayerEngine.mode) {
            PlayMode.ORDER -> R.drawable.ic_order
            PlayMode.LOOP -> R.drawable.ic_repeat
            PlayMode.SINGLE -> R.drawable.ic_repeat_one
            PlayMode.SHUFFLE -> R.drawable.ic_shuffle
        }
        binding.btnMode.setImageResource(icon)
    }

    private fun lyricModeText(): String = when (lyricMode) {
        1 -> "纯原文"
        2 -> "纯翻译"
        else -> "双语歌词"
    }

    private fun updateTimerLabel() {
        if (PlayerEngine.hasSleepTimer()) {
            binding.tvSleep.visibility = View.VISIBLE
            binding.tvSleep.text = "⏱ " + PlayerEngine.sleepLabel()
            binding.tvSleep.setOnClickListener { TimerDialogs.show(this) }
        } else {
            binding.tvSleep.visibility = View.GONE
        }
    }

    // ---------------- 收藏 ----------------

    private fun updateFavIcon(song: Song) {
        val liked = if (Session.isLoggedIn()) Session.isLiked(song.id) else Session.isLocalLiked(song.id)
        binding.btnFav.setImageResource(if (liked) R.drawable.ic_heart else R.drawable.ic_heart_outline)
        binding.btnFav.setColorFilter(if (liked) Color.parseColor("#EC4141") else Color.WHITE)
    }

    private fun onFavClick() {
        val song = PlayerEngine.currentSong() ?: return
        if (!Session.isLoggedIn()) {
            val liked = Session.toggleLocalLiked(song.id)
            updateFavIcon(song)
            toast(if (liked) getString(R.string.fav_success_local) else getString(R.string.fav_cancel_local))
            return
        }
        val target = !Session.isLiked(song.id)
        scope.launch {
            val j = withContext(Dispatchers.IO) { NeteaseApi.likeSong(this@PlayerActivity, song.id, target) }
            if (j.optInt("code", -1) == 200) {
                Session.setLiked(song.id, target)
                updateFavIcon(song)
                toast(if (target) getString(R.string.fav_success) else getString(R.string.fav_cancel))
            } else {
                toast(getString(R.string.fav_fail))
            }
        }
    }

    private fun ensureLikedLoaded() {
        if (!Session.isLoggedIn() || Session.likedLoaded) return
        scope.launch {
            val ids = withContext(Dispatchers.IO) { NeteaseApi.likelist(this@PlayerActivity, Session.uid) }
            Session.setLikedIds(ids)
            PlayerEngine.currentSong()?.let { updateFavIcon(it) }
        }
    }

    // ---------------- 更多菜单 (毛玻璃) ----------------

    private fun showMoreMenu() {
        val timerItem = if (PlayerEngine.hasSleepTimer()) "定时关闭（${PlayerEngine.sleepLabel()}）" else "定时关闭"
        GlassDialogs.options(
            this,
            "更多",
            listOf(
                "歌词模式：${lyricModeText()}",
                "加入歌单",
                timerItem,
                getString(R.string.quality_verify),
                "歌词偏移校准",
                "歌曲详情"
            ),
            subtitle = PlayerEngine.currentSong()?.name
        ) { idx ->
            when (idx) {
                0 -> {
                    lyricMode = (lyricMode + 1) % 3
                    getSharedPreferences("player_prefs", MODE_PRIVATE).edit().putInt("lyric_mode", lyricMode).apply()
                    lyricAdapter.translationMode = lyricMode
                    lyricAdapter.notifyDataSetChanged()
                    toast("歌词模式：${lyricModeText()}")
                    if (!showingLyrics) setLyricStage(true)
                }
                1 -> PlayerEngine.currentSong()?.let { PlaylistPicker.show(this, it) }
                2 -> TimerDialogs.show(this)
                3 -> QualityDialogs.verify(this)
                4 -> showLyricCalibrate()
                5 -> showSongDetail()
            }
        }
    }

    private fun showSongDetail() {
        val song = PlayerEngine.currentSong() ?: return
        val info = PlayerEngine.currentPlayInfo
        val sb = StringBuilder()
        sb.append("歌名：").append(song.name).append('\n')
        sb.append("歌手：").append(song.artists).append('\n')
        sb.append("专辑：").append(song.album.ifBlank { "未知" }).append('\n')
        sb.append("时长：").append(formatMs(song.duration)).append('\n')
        sb.append("歌曲 ID：").append(song.id).append('\n')
        sb.append("来源歌单：").append(PlayerEngine.queueSourceName.ifBlank { "单曲/队列" }).append('\n')
        if (info != null) {
            sb.append("实际音质：").append(info.level.ifBlank { "未知" }).append('\n')
            val br = info.actualBr(song.duration)
            if (br > 0) sb.append("实际码率：").append(br).append(" kbps\n")
            sb.append("音源通道：").append(com.xbfhm.misakamusic.net.FreeMusicResolver.channelLabel(info.source))
        }
        GlassDialogs.info(this, "歌曲详情", sb.toString())
    }

    // ---------------- 歌词 (原文/双语/翻译 + 校准) ----------------

    private fun loadLyric(song: Song) {
        lyricLoadingId = song.id
        loadedLyricSongId = song.id
        val sid = song.id
        scope.launch {
            val parsed = try {
                withContext(Dispatchers.IO) {
                    val j = NeteaseApi.lyric(this@PlayerActivity, sid)
                    val lrc = j.optJSONObject("lrc")?.optString("lyric", "") ?: ""
                    val tlyric = j.optJSONObject("tlyric")?.optString("lyric", "") ?: ""
                    buildLyricLines(lrc, tlyric)
                }
            } catch (e: Exception) {
                Logger.warn("Lyric", "歌词加载失败 songId=$sid: ${e.message}")
                emptyList()
            }
            if (loadedLyricSongId != sid || isFinishing || isDestroyed) return@launch
            lyricLoadingId = -1L
            lyricLines.clear()
            if (parsed.isEmpty()) lyricLines.add(LyricLine(0L, "暂无歌词", "")) else lyricLines.addAll(parsed)
            lyricAdapter.currentIndex = -1
            lyricAdapter.notifyDataSetChanged()
            needInitialLyricCenter = true
            lastLyricIdx = -1
            binding.rvLyric.post { updateLyricHighlight(PlayerEngine.player.currentPosition, forceCenter = true) }
        }
    }

    /** 解析 LRC 并合并翻译: 允许 ±600ms 时间戳误差匹配 (旧版要求毫秒完全相等, 差几毫秒就丢翻译) */
    private fun buildLyricLines(lrc: String, tlyric: String): List<LyricLine> {
        val main = parseLrc(lrc).distinctBy { it.first }
        val trans = parseLrc(tlyric).distinctBy { it.first }
        if (trans.isEmpty()) return main.map { LyricLine(it.first, it.second, "") }
        val used = BooleanArray(trans.size)
        val out = ArrayList<LyricLine>(main.size)
        for ((t, text) in main) {
            var best = -1
            var bestDiff = Long.MAX_VALUE
            for (j in trans.indices) {
                if (used[j]) continue
                val d = Math.abs(trans[j].first - t)
                if (d <= 600 && d < bestDiff) {
                    best = j
                    bestDiff = d
                }
            }
            val tr = if (best >= 0) {
                used[best] = true
                trans[best].second
            } else ""
            out.add(LyricLine(t, text, tr))
        }
        return out
    }

    private fun parseLrc(lrc: String): List<Pair<Long, String>> {
        val result = ArrayList<Pair<Long, String>>()
        val regex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]""")
        for (raw in lrc.split("\n")) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val matches = regex.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = line.substringAfterLast("]").trim()
            if (text.isEmpty() || text.startsWith("纯音乐")) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracStr = m.groupValues[3]
                val frac = if (fracStr.isEmpty()) 0L else fracStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                result.add((min * 60000L + sec * 1000L + frac) to text)
            }
        }
        return result.sortedBy { it.first }
    }

    private var needInitialLyricCenter = true

    private fun findCurrentLine(pos: Long): Int {
        if (lyricLines.isEmpty()) return -1
        var idx = -1
        for (i in lyricLines.indices) {
            if (lyricLines[i].timeMs + lrcOffset <= pos) idx = i else break
        }
        return idx.coerceAtLeast(0)
    }

    private fun updateLyricHighlight(pos: Long, forceCenter: Boolean = false) {
        if (lyricLines.isEmpty()) return
        val idx = findCurrentLine(pos)
        val changed = idx != lyricAdapter.currentIndex
        lyricAdapter.currentIndex = idx
        if (changed) lyricAdapter.notifyDataSetChanged()

        if (needInitialLyricCenter || forceCenter) {
            needInitialLyricCenter = false
            lastLyricIdx = idx
            centerOnLine(idx, smooth = false)
            return
        }
        if (System.currentTimeMillis() < manualLyricScrollUntil) return
        if (lastLyricIdx != idx) {
            lastLyricIdx = idx
            centerOnLine(idx, smooth = true)
        }
    }

    private fun centerOnLine(idx: Int, smooth: Boolean, attempt: Int = 0) {
        if (idx !in 0 until lyricAdapter.itemCount) return
        val rv = binding.rvLyric
        if (rv.height <= 0) {
            if (attempt < 15) rv.post { centerOnLine(idx, smooth, attempt + 1) }
            return
        }
        val vh = lyricLm.findViewByPosition(idx)
        if (vh == null) {
            lyricLm.scrollToPositionWithOffset(idx, (rv.height / 2) - rv.paddingTop - 50.dpInt())
            rv.post {
                val v2 = lyricLm.findViewByPosition(idx) ?: return@post
                val dy = (v2.top + v2.height / 2) - rv.height / 2
                rv.scrollBy(0, dy)
            }
            return
        }
        val dy = (vh.top + vh.height / 2) - rv.height / 2
        if (smooth) rv.smoothScrollBy(0, dy) else rv.scrollBy(0, dy)
    }

    private fun Int.dpInt(): Int = (this * resources.displayMetrics.density).toInt()

    private fun showLyricCalibrate() {
        val opts = listOf("歌词提前 1 秒 (-1000ms)", "歌词提前 0.5 秒 (-500ms)", "重置偏移", "歌词延后 0.5 秒 (+500ms)", "歌词延后 1 秒 (+1000ms)")
        val deltas = longArrayOf(-1000L, -500L, -lrcOffset, 500L, 1000L)
        GlassDialogs.options(this, "歌词偏移校准", opts, subtitle = "当前偏移：${lrcOffset} ms（长按歌词可跳转到该句）") { idx ->
            lrcOffset += deltas[idx]
            lastLyricIdx = -1
            updateLyricHighlight(PlayerEngine.player.currentPosition, forceCenter = true)
            toast("歌词偏移：${lrcOffset} ms")
        }
    }

    private fun formatMs(ms: Long): String {
        if (ms < 0) return "0:00"
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        vinylAnimator?.cancel()
        vinylAnimator = null
        scope.cancel()
        super.onDestroy()
    }
}
