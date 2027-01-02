package com.xbfhm.misakamusic.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.xbfhm.misakamusic.data.ListenStatsStore
import com.xbfhm.misakamusic.data.PlayHistoryStore
import com.xbfhm.misakamusic.model.PlayUrlInfo
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.net.Session
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PlayMode { ORDER, LOOP, SINGLE, SHUFFLE }

/** 定时关闭模式 */
enum class SleepMode { OFF, DURATION, AFTER_SONG }

/**
 * 全局播放引擎 (单例)
 *
 * 职责: 播放队列 / 播放控制 / 音源解析 / 网易云听歌记录上报 / 定时关闭。
 */
object PlayerEngine {

    private lateinit var appCtx: Context
    private var listenerAttached = false

    private var playerReady = false

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        mode = try {
            PlayMode.valueOf(appCtx.getSharedPreferences("player_prefs", Context.MODE_PRIVATE).getString("play_mode", "ORDER") ?: "ORDER")
        } catch (_: Exception) { PlayMode.ORDER }
        ensurePlayer()
        startScrobbleTicker()
    }

    val player: ExoPlayer by lazy { ExoPlayer.Builder(appCtx).build() }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val songs = mutableListOf<Song>()
    var currentIndex: Int = -1
        private set
    var mode: PlayMode = PlayMode.ORDER
        private set
    var queueTag: Long = -1L

    private val shuffleQueue = ArrayDeque<Int>()
    private val history = ArrayDeque<Int>()
    private var consecutiveFail = 0
    private var preloadJob: Job? = null

    /**
     * 音源解析器: 传入歌曲 id, 返回**带真实音质信息**的结果。
     *
     * ★ 以前返回的只是一个 URL 字符串, 界面根本不知道服务器实际给了什么音质,
     *   所以「改了音质到底有没有生效」无从验证。现在连同 level/br/size 一起返回。
     */
    var urlResolver: (suspend (Long) -> PlayUrlInfo?)? = null

    var listener: ((Song?) -> Unit)? = null
    var onPlayState: (() -> Unit)? = null

    /** 当前歌曲实际解析到的音源信息 (音质自检 / 播放页展示用) */
    @Volatile
    var currentPlayInfo: PlayUrlInfo? = null
        private set

    /** 音源解析完成回调 (主线程), 用于刷新「实际音质」显示 */
    var onQualityResolved: ((PlayUrlInfo) -> Unit)? = null

    /** 切换音质后清掉旧的解析结果, 让界面显示「解析中」 */
    fun clearResolved() {
        currentPlayInfo = null
    }

    /**
     * 保持当前播放位置, 用新的音质档位重新解析并续播。
     * 这是「切换音质真的生效」的关键动作。
     */
    fun reloadCurrentQuality() {
        if (currentIndex !in songs.indices) return
        val pos = runCatching { player.currentPosition }.getOrDefault(0L)
        val playing = runCatching { player.isPlaying }.getOrDefault(false)
        Logger.log("Player", "按新音质重新解析: ${songs[currentIndex].name} @${pos}ms, autoPlay=$playing")
        resolveAndPlay(pos, playing)
    }

    /** 队列来源展示名 (如「我喜欢的音乐」歌单名, 显示在播放页顶部居中) */
    var queueSourceName: String = ""

    /** 队列内容变动回调 (添加下一首 / 移除曲目时刷新队列弹窗) */
    var onQueueChanged: (() -> Unit)? = null

    /**
     * 听歌时长增量上报: (songId, sourceId, 本次新增NCBL_PLD秒数, 歌曲总时长秒, 本次weblog_play秒数>0时也发一次weblog)
     * @return true 表示需要发送的通道均已被服务端受理
     */
    var scrobbleReporter: (suspend (songId: Long, sourceId: Long, pldSec: Int, durationSec: Long, webPlaySec: Int) -> Boolean)? = null

    /** 播放开始上报 (startplay): (songId, sourceId, 歌曲总时长秒) -> 是否成功 */
    var scrobbleStartReporter: (suspend (songId: Long, sourceId: Long, durationSec: Long) -> Boolean)? = null

    /** 上报结果回调 (主线程): (成功?, 文案) —— 用于界面提示「已同步到网易云」 */
    var onScrobbleResult: ((Boolean, String) -> Unit)? = null

    private fun ensurePlayer() {
        if (listenerAttached) return
        listenerAttached = true
        playerReady = true
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                onPlayState?.invoke()
                Logger.log("Player", "state=${stateName(state)}")
                if (state == Player.STATE_ENDED) {
                    onSongEnded()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Logger.log("Player", "isPlaying=$isPlaying")
                if (isPlaying) scrobbleResume() else scrobblePause()
            }

            override fun onPlayerError(error: PlaybackException) {
                Logger.log("Player", "错误: ${error.errorCodeName} ${error.message}")
                consecutiveFail++
                if (consecutiveFail >= songs.size.coerceAtLeast(1)) {
                    consecutiveFail = 0
                    player.pause()
                    toast("当前队列暂无可用音源")
                    return
                }
                toast(unplayableMsg(currentSong()))
                autoNext()
            }
        })
    }

    private fun stateName(s: Int) = when (s) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN"
    }

    /**
     * 启动前台播放服务。
     * 必须在 player.play() 之前调用，否则系统 5 秒超时会杀进程。
     */
    fun ensureService() {
        try {
            val intent = Intent(appCtx, PlaybackService::class.java)
            appCtx.startForegroundService(intent)
            Logger.log("Player", "PlaybackService startForegroundService 已调用")
        } catch (e: Exception) {
            Logger.log("Player", "启动 PlaybackService 失败: ${e.message}")
        }
    }

    fun currentSong(): Song? = if (currentIndex in songs.indices) songs[currentIndex] else null

    fun isPlaying(): Boolean = player.isPlaying

    fun hasQueue(): Boolean = songs.isNotEmpty()

    fun queue(): List<Song> = songs.toList()

    fun setPlaylist(tag: Long, list: List<Song>, startIndex: Int = 0, randomStart: Boolean = false) {
        preloadJob?.cancel()
        songs.clear(); songs.addAll(list)
        history.clear(); shuffleQueue.clear()
        consecutiveFail = 0
        queueTag = tag
        queueSourceName = ""
        if (list.isEmpty()) {
            currentIndex = -1
            listener?.invoke(null)
            return
        }
        val start = if (randomStart && list.size > 1) {
            list.indices.random()
        } else {
            startIndex.coerceIn(0, list.size - 1)
        }
        // 记录队列快照, 供「定时播放」在 App 被杀后恢复
        PlayQueueStore.save(appCtx, tag, list, start)
        playAt(start)
    }

    fun playFromList(index: Int) {
        if (index !in songs.indices) return
        playAt(index)
        if (mode == PlayMode.SHUFFLE) rebuildShuffle()
    }

    fun playAt(index: Int) {
        if (index !in songs.indices) return
        // 切歌前结算上一首的听歌记录
        scrobbleSwitch()
        currentIndex = index
        history.addLast(index)
        if (history.size > 200) history.removeFirst()
        listener?.invoke(songs[index])
        Logger.log("Player", "播放 [${index + 1}/${songs.size}] ${songs[index].name} - ${songs[index].artists}")
        // ★ 先启动服务，再解析 URL 播放 (系统要求 startForegroundService 后 5 秒内 startForeground)
        ensureService()
        resolveAndPlay()
    }

    private suspend fun resolveUrl(id: Long): PlayUrlInfo? {
        val resolver = urlResolver ?: return null
        return withContext(Dispatchers.IO) {
            try {
                resolver.invoke(id)
            } catch (e: Exception) {
                Logger.log("Player", "解析URL失败 id=$id: ${e.message}")
                null
            }
        }
    }

    private fun resolveAndPlay(startMs: Long = 0L, autoPlay: Boolean = true) {
        val song = currentSong() ?: return
        val id = song.id
        preloadJob?.cancel()
        preloadJob = scope.launch {
            Logger.log("Player", "正在解析音源: ${song.name} (id=$id)")
            val info = resolveUrl(id)
            val url = info?.url
            if (url.isNullOrEmpty()) {
                Logger.log("Player", "音源解析失败: url为空")
                consecutiveFail++
                if (consecutiveFail >= songs.size.coerceAtLeast(1)) {
                    consecutiveFail = 0
                    player.pause()
                    toast("当前队列暂无可用音源")
                    return@launch
                }
                toast(unplayableMsg(song))
                autoNext()
            } else {
                consecutiveFail = 0
                currentPlayInfo = info
                val actualBr = info.actualBr(song.duration)
                Logger.log(
                    "Player",
                    "音源解析成功: 请求=${info.requested} 实际=${info.level} ${actualBr}kbps " +
                        "size=${info.size} 降级=${info.downgraded()}"
                )
                onQualityResolved?.invoke(info)
                // 写入本地播放历史 (最多 300 条, 同曲去重置顶)
                runCatching { PlayHistoryStore.record(song) }
                val item = MediaItem.Builder()
                    .setUri(url)
                    .setMediaId(id.toString())
                    .setMediaMetadata(MediaMetadata.Builder()
                        .setTitle(song.name)
                        .setArtist(song.artists)
                        .setAlbumTitle(song.album)
                        .setArtworkUri(if (song.cover.isNotBlank()) Uri.parse(song.cover) else null)
                        .build())
                    .build()
                player.setMediaItem(item)
                player.prepare()
                if (startMs > 0L) player.seekTo(startMs)
                if (autoPlay) player.play()
            }
        }
    }

    private fun unplayableMsg(song: Song?): String = when {
        song == null -> "无法播放"
        song.fee > 0 && !Session.isLoggedIn() -> "《${song.name}》需要 VIP，请先登录网易云账号"
        song.fee > 0 -> "《${song.name}》需要 VIP 会员"
        else -> "《${song.name}》无法播放（可能已下架或无版权）"
    }

    /** 一首歌自然播完 */
    private fun onSongEnded() {
        if (mode == PlayMode.SINGLE && sleepState != SleepMode.AFTER_SONG) {
            scrobbleFinish("单曲循环重播")
            scrobbleSwitch(resetOnly = true)
            scSongId = -1L
            player.seekTo(0)
            ensureService()
            player.play()
            onQueueChanged?.invoke()
            return
        }
        scrobbleFinish("播完")
        scrobbleSwitch(resetOnly = true)
        scSongId = -1L
        if (sleepState == SleepMode.AFTER_SONG) {
            sleepState = SleepMode.OFF
            sleepEndMs = 0
            player.pause()
            toast("定时关闭：当前歌曲已播完，已停止")
            return
        }
        autoNext()
    }

    fun autoNext() {
        if (songs.isEmpty()) return
        when (mode) {
            PlayMode.ORDER -> {
                if (currentIndex >= songs.size - 1) {
                    player.seekTo(0)
                    player.pause()
                    return
                }
                playAt(currentIndex + 1)
            }
            PlayMode.LOOP, PlayMode.SINGLE -> playAt((currentIndex + 1) % songs.size)
            PlayMode.SHUFFLE -> {
                if (shuffleQueue.isEmpty()) rebuildShuffle()
                if (shuffleQueue.isEmpty()) return
                playAt(shuffleQueue.removeFirst())
            }
        }
    }

    fun next() = autoNext()

    fun prev() {
        if (songs.isEmpty()) return
        if (player.currentPosition > 3000) { player.seekTo(0); return }
        if (history.size > 1) {
            history.removeLast()
            val prevIdx = history.removeLast()
            playAt(prevIdx)
        } else {
            player.seekTo(0)
        }
    }

    private fun rebuildShuffle() {
        val list = (0 until songs.size).toMutableList()
        if (currentIndex in list && songs.size > 1) list.remove(currentIndex)
        list.shuffle()
        shuffleQueue.clear()
        shuffleQueue.addAll(list)
    }

    fun setPlayMode(m: PlayMode) {
        mode = m
        if (mode == PlayMode.SHUFFLE) rebuildShuffle()
        appCtx.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)
            .edit().putString("play_mode", mode.name).apply()
        onQueueChanged?.invoke()
    }

    /** 自检用: 立即把当前已累计的未上报秒数 (>=5s) 提交一次 */
    fun flushNowForTest() {
        flushScrobble("手动自检", minSec = 5, remainderOnly = true)
    }

    fun toggleMode(): PlayMode {
        mode = when (mode) {
            PlayMode.ORDER -> PlayMode.LOOP
            PlayMode.LOOP -> PlayMode.SINGLE
            PlayMode.SINGLE -> PlayMode.SHUFFLE
            PlayMode.SHUFFLE -> PlayMode.ORDER
        }
        if (mode == PlayMode.SHUFFLE) rebuildShuffle()
        appCtx.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)
            .edit().putString("play_mode", mode.name).apply()
        return mode
    }

    /** 下一首播放: 插入到当前曲目之后, 不打断当前播放 */
    fun playNextInQueue(song: Song) {
        if (songs.isEmpty()) {
            setPlaylist(-1L, listOf(song), 0)
            return
        }
        val pos = (currentIndex + 1).coerceIn(0, songs.size)
        songs.add(pos, song)
        if (mode == PlayMode.SHUFFLE) rebuildShuffle()
        PlayQueueStore.save(appCtx, queueTag, songs, currentIndex)
        onQueueChanged?.invoke()
        toast("已加入下一首播放：《${song.name}》")
    }

    /** 从当前播放队列移除一首 (若移除的是正在播放的曲目, 自动播放下一首) */
    fun removeQueueItem(index: Int): Boolean {
        if (index !in songs.indices) return false
        val wasCurrent = index == currentIndex
        songs.removeAt(index)
        if (songs.isEmpty()) {
            stopAndClear()
            return true
        }
        if (wasCurrent) {
            val target = minOf(index, songs.lastIndex)
            currentIndex = -1
            playAt(target)
        } else {
            if (index < currentIndex) currentIndex--
            if (mode == PlayMode.SHUFFLE) rebuildShuffle()
            PlayQueueStore.save(appCtx, queueTag, songs, currentIndex)
        }
        onQueueChanged?.invoke()
        return true
    }

    fun togglePlayPause() {
        if (currentIndex < 0) return
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            ensureService()
            player.prepare()
            player.play()
        }
    }

    fun seekTo(ms: Long) { player.seekTo(ms) }

    fun playModeLabel(): String = when (mode) {
        PlayMode.ORDER -> "顺序播放"
        PlayMode.LOOP -> "列表循环"
        PlayMode.SINGLE -> "单曲循环"
        PlayMode.SHUFFLE -> "随机播放"
    }

    fun stopAndClear() {
        scrobbleFinish("停止")
        scrobbleSwitch(resetOnly = true)
        scSongId = -1L
        player.stop()
        songs.clear()
        currentIndex = -1
        history.clear()
        shuffleQueue.clear()
        currentPlayInfo = null
        listener?.invoke(null)
    }

    /** 歌曲时长 (音质自检时用文件大小反推码率) */
    fun durationMs(): Long = currentSong()?.duration ?: 0L

    // ==================== 听歌记录上报 (同步到网易云) ====================

    /**
     * 网易云计入一次有效播放的基础门槛 (秒)。
     * 策略:
     *  1. 播放开始: 发一次 startplay + NCBL _plv (进「最近播放」);
     *  2. 播放过程中每累计满 30 秒: 增量发 NCBL _pld 时长 (涨「听歌时长」), 同时在首次满 30 秒时发一次 weblog play (涨「播放次数」);
     *  3. 暂停 / 切歌 / 播完: 结算剩余秒数 (未达 30s 的尾数保留合并, 播完时 >=8s 尾数也会补发);
     *  4. 先在主线程扣减待发秒数再异步上传, 失败再退回待发池 (防重复上报, 防切歌丢时长)。
     */
    private const val MIN_REPORT_SEC = 30

    private var scSongId = -1L
    private var scSongDuration = 0L
    private var scPendingSec = 0       // 尚未成功上报的秒数
    private var scSessionPlayedSec = 0 // 本首本次会话累计播放秒数 (算 weblog time 用)
    private var scAnchorMs = 0L        // 正在播放时的计时锚点 (仅主线程访问)
    private var scStartSent = false
    private var scWebPlaySent = false
    private var scReportedOnce = false
    private var scAuthWarned = false

    private fun startScrobbleTicker() {
        scope.launch {
            while (isActive) {
                delay(4000)
                try {
                    if (scAnchorMs > 0L && runCatching { player.isPlaying }.getOrDefault(false)) {
                        flushScrobble("定时累计", minSec = MIN_REPORT_SEC)
                    }
                } catch (e: Exception) {
                    Logger.warn("Scrobble", "定时结算异常: ${e.message}")
                }
            }
        }
    }

    private fun thresholdForSong(minSec: Int = MIN_REPORT_SEC): Int {
        return if (scSongDuration in 1 until 60) (scSongDuration.toInt() / 2).coerceAtLeast(5) else minSec
    }

    private fun scrobbleResume() {
        val song = currentSong() ?: return
        if (scSongId != song.id) {
            scSongId = song.id
            scPendingSec = 0
            scSessionPlayedSec = 0
            scStartSent = false
            scWebPlaySent = false
            scAnchorMs = 0L
        }
        scSongDuration = (song.duration / 1000).coerceAtLeast(1)
        if (!scStartSent) {
            scStartSent = true
            val id = song.id
            val src = if (queueTag > 0) queueTag else Session.likedPlaylistId
            val dur = scSongDuration
            scope.launch {
                val ok = try {
                    withContext(Dispatchers.IO) { scrobbleStartReporter?.invoke(id, src, dur) } ?: false
                } catch (e: Exception) {
                    Logger.warn("Scrobble", "startplay 上报异常: ${e.message}")
                    false
                }
                Logger.log("Scrobble", "startplay/PLV 上报 songId=$id src=$src -> $ok")
            }
        }
        if (scAnchorMs == 0L) scAnchorMs = System.currentTimeMillis()
        Logger.log("Scrobble", "计时中: ${song.name} (id=${song.id}, dur=${scSongDuration}s)")
    }

    private fun scrobblePause() {
        flushScrobble("暂停", minSec = MIN_REPORT_SEC)
        scAnchorMs = 0L
        Logger.log("Scrobble", "暂停, 待上报余额 ${scPendingSec}s")
    }

    private fun scrobbleSwitch(resetOnly: Boolean = false) {
        if (!resetOnly) flushScrobble("切歌", minSec = 25)
        scAnchorMs = 0L
        scPendingSec = 0
        scSessionPlayedSec = 0
        scStartSent = false
        scWebPlaySent = false
        scSongId = -1L
    }

    private fun scrobbleFinish(reason: String) {
        if (scAnchorMs > 0L || scPendingSec > 0) {
            // 自然播完时尾数 >=8s 且本曲总播放 >=20s 也补发
            val remain = (System.currentTimeMillis() - scAnchorMs).let { if (scAnchorMs > 0L) (it / 1000).toInt() else 0 }
            val force = remain >= 0 && (scPendingSec + remain >= 8) && (scSessionPlayedSec + remain >= 20)
            flushScrobble(reason, minSec = if (force) 1 else MIN_REPORT_SEC, remainderOnly = force)
        }
    }

    /** 主线程调用: 把墙钟走过的时间累加进待发秒数并更新锚点 */
    private fun accumulateWall() {
        if (scAnchorMs > 0L) {
            val now = System.currentTimeMillis()
            val d = ((now - scAnchorMs) / 1000).toInt()
            if (d > 0) {
                scPendingSec += d
                scSessionPlayedSec += d
                runCatching { ListenStatsStore.add(d) }
                scAnchorMs = now
            }
        }
    }

    private fun flushScrobble(reason: String, minSec: Int, remainderOnly: Boolean = false) {
        accumulateWall()
        val id = scSongId
        if (id <= 0) return
        val threshold = thresholdForSong(minSec)
        var pldDelta = when {
            scPendingSec >= threshold -> scPendingSec
            remainderOnly && scPendingSec >= 8 -> scPendingSec
            else -> 0
        }
        val needWeb = !scWebPlaySent && scSessionPlayedSec >= threshold
        if (!needWeb && pldDelta <= 0) {
            if (scPendingSec > 0) Logger.log("Scrobble", "($reason) 已累计 ${scSessionPlayedSec}s, 待发 ${scPendingSec}s (< ${threshold}s 门槛), 继续累计")
            return
        }
        if (!Session.isLoggedIn()) {
            // 未登录时不无限堆积内存计数, 只记本地时长
            if (scPendingSec > 0) {
                Logger.log("Scrobble", "未登录, 跳过云端上报 (本地时长已记录)")
                scPendingSec = 0
            }
            return
        }
        if (!Session.syncPlayRecord) return

        val webPlaySec = if (needWeb) scSessionPlayedSec.coerceAtMost(scSongDuration.toInt()).coerceAtLeast(30) else 0
        // 主线程先扣减, 网络失败再退回
        val deducted = pldDelta
        scPendingSec = (scPendingSec - deducted).coerceAtLeast(0)
        if (needWeb) scWebPlaySent = true
        val src = if (queueTag > 0) queueTag else Session.likedPlaylistId
        val dur = scSongDuration
        val needPld = deducted > 0
        if (needPld) pldDelta = deducted

        Session.lastSyncRequestAt = System.currentTimeMillis()
        Logger.log("Scrobble", "($reason) 提交 songId=$id pld=+${pldDelta}s webPlay=${webPlaySec}s src=$src dur=${dur}s")
        scope.launch {
            val ok = try {
                withContext(Dispatchers.IO) {
                    scrobbleReporter?.invoke(id, src, if (needPld) pldDelta else 0, dur, webPlaySec)
                } ?: false
            } catch (e: Exception) {
                Logger.warn("Scrobble", "上报异常: ${e.javaClass.simpleName}: ${e.message}")
                false
            }
            Logger.log("Scrobble", "结算回调 songId=$id pld=$pldDelta web=$webPlaySec ok=$ok")
            if (ok) {
                Session.lastSyncTime = System.currentTimeMillis()
                Session.lastSyncAuthFail = false
                scAuthWarned = false
                if (!scReportedOnce) {
                    scReportedOnce = true
                    onScrobbleResult?.invoke(true, "已同步听歌记录到网易云")
                }
            } else {
                // 失败退回待发池 (不无限超出单曲时长, 防止断网长时间堆积)
                scPendingSec = (scPendingSec + pldDelta).coerceAtMost((dur * 2).coerceAtLeast(60).toInt())
                if (!ok && needWeb) scWebPlaySent = false
                if (Session.lastSyncAuthFail && !scAuthWarned) {
                    scAuthWarned = true
                    onScrobbleResult?.invoke(false, "听歌时长同步失败：网易云 Cookie 已失效，请重新扫码登录")
                }
            }
        }
    }

    // ==================== 定时关闭 ====================

    @Volatile
    private var sleepState: SleepMode = SleepMode.OFF
    private var sleepEndMs: Long = 0
    private var sleepJob: Job? = null

    /** 定时关闭: [minutes] 分钟后停止播放 (最后 10 秒音量渐弱) */
    fun setSleepTimer(minutes: Int) {
        cancelSleepTimer()
        if (minutes <= 0) return
        sleepState = SleepMode.DURATION
        sleepEndMs = System.currentTimeMillis() + minutes * 60_000L
        Logger.log("Timer", "定时关闭已设置: ${minutes} 分钟")
        sleepJob = scope.launch {
            try {
                while (isActive) {
                    val left = sleepEndMs - System.currentTimeMillis()
                    if (left <= 0) break
                    if (left <= 10_000) {
                        // 最后 10 秒淡出, 避免突然静音
                        player.volume = (left / 10_000f).coerceIn(0f, 1f)
                    }
                    delay(400)
                }
            } finally {
                player.volume = 1f
            }
            sleepEndMs = 0
            sleepState = SleepMode.OFF
            if (player.isPlaying) player.pause()
            toast("定时关闭：已停止播放")
            Logger.log("Timer", "定时关闭触发, 已暂停")
            onPlayState?.invoke()
        }
    }

    /** 播完当前歌曲后停止 */
    fun setSleepAfterCurrentSong() {
        cancelSleepTimer()
        sleepState = SleepMode.AFTER_SONG
        Logger.log("Timer", "定时关闭: 播完当前歌曲后停止")
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepState = SleepMode.OFF
        sleepEndMs = 0
        if (playerReady) player.volume = 1f
    }

    fun hasSleepTimer(): Boolean = sleepState != SleepMode.OFF

    fun currentSleepMode(): SleepMode = sleepState

    fun sleepRemainingMs(): Long = (sleepEndMs - System.currentTimeMillis()).coerceAtLeast(0)

    /** 定时关闭的展示文案 (无定时返回空串) */
    fun sleepLabel(): String = when (sleepState) {
        SleepMode.OFF -> ""
        SleepMode.AFTER_SONG -> "定时关闭：播完当前歌曲停止"
        SleepMode.DURATION -> {
            val s = sleepRemainingMs() / 1000
            "定时关闭：还剩 %d:%02d".format(s / 60, s % 60)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
    }
}