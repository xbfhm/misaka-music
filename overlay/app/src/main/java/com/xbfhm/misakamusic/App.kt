package com.xbfhm.misakamusic

import android.app.Application
import android.content.Intent
import com.xbfhm.misakamusic.net.Device
import com.xbfhm.misakamusic.net.GdApi
import com.xbfhm.misakamusic.net.NeteaseApi
import com.xbfhm.misakamusic.net.LoginChecker
import com.xbfhm.misakamusic.net.PlayUrlCache
import com.xbfhm.misakamusic.data.LocalPlaylistStore
import com.xbfhm.misakamusic.data.ListenStatsStore
import com.xbfhm.misakamusic.data.PlayHistoryStore
import com.xbfhm.misakamusic.net.Session
import com.xbfhm.misakamusic.player.PlayerEngine
import com.xbfhm.misakamusic.theme.BackgroundPrefs
import com.xbfhm.misakamusic.theme.ThemePrefs
import com.xbfhm.misakamusic.ui.CrashActivity
import com.xbfhm.misakamusic.util.Logger

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Logger.init(this)

        // 1. 最先注册崩溃处理器: 内存日志 + 堆栈落盘 (内部存储, 兼容 Android 11+ 分区存储) + 崩溃详情页
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val stack = Logger.redact(android.util.Log.getStackTraceString(throwable))
            Logger.error("Crash", "未捕获异常在线程 ${thread.name}", throwable)

            // 落盘: 内部存储 filesDir/crash.log (最多保留最近 200KB, 防止无限膨胀)
            try {
                val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date())
                val f = java.io.File(filesDir, "crash.log")
                if (f.length() > 200 * 1024) f.delete()
                f.appendText("\n===== $time · ${throwable.javaClass.name} =====\n$stack\n")
            } catch (_: Throwable) {
            }

            // 展示崩溃详情页 (纯代码 UI + 系统主题, 尽量不依赖自定义资源)
            val shown = try {
                startActivity(
                    Intent(this, CrashActivity::class.java)
                        .putExtra(CrashActivity.EXTRA_STACK, stack)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            } catch (_: Throwable) {
                false
            }

            val finishProcess = {
                if (defaultHandler != null) {
                    defaultHandler.uncaughtException(thread, throwable)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
            if (shown) {
                // 已显示我们自己的崩溃详情页: 不再走系统 defaultHandler (否则系统弹窗会盖住详情页)
                Thread {
                    try {
                        Thread.sleep(3000)
                    } catch (_: InterruptedException) {
                    }
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                }.apply { isDaemon = false }.start()
            } else {
                finishProcess()
            }
        }

        // 2. 说明: 这里**不**使用 Material You 系统动态取色 (DynamicColors)。
        //    原因是它按系统壁纸给 Material 控件重新着色, 会与 App 自己的「封面动态取色」
        //    互相打架 (同一个界面出现两套主色)。本 App 的统一配色由 ThemeManager 提供。
        Logger.log("App", "使用内置动态取色(封面取色), 已跳过系统 Material You 取色")

        Logger.log("App", "=== 应用启动 ===")

        // 3. 初始化设备信息
        Device.init(this)
        Logger.log("App", "Device 初始化完成: ${Device.MOBILE_NAME}")

        // 3.5 主题偏好 (动态取色开关 / 固定主题色) —— 必须在任何界面绘制前生效
        ThemePrefs.init(this)
        ThemePrefs.apply(animate = false)
        Logger.log("App", "主题初始化完成: dynamic=${ThemePrefs.dynamicColor}")

        // 3.6 自定义背景 / 播放历史 / 本地歌单
        BackgroundPrefs.init(this)
        PlayHistoryStore.init(this)
        LocalPlaylistStore.init(this)
        ListenStatsStore.init(this)
        Logger.log(
            "App",
            "背景=${if (BackgroundPrefs.enabled) BackgroundPrefs.cacheKey() else "关闭"}, " +
                "历史=${PlayHistoryStore.size()}条, 本地歌单=${LocalPlaylistStore.count()}个, " +
                "听歌时长=${ListenStatsStore.totalSec()}秒"
        )

        // 4. 初始化 Session
        Session.init(this)
        Logger.log("App", "Session 初始化完成: loggedIn=${Session.isLoggedIn()}, uid=${Session.uid}")

        // 4.5 默认播放源 / 音质 兜底值打印 (便于排查"同步失效"类问题)
        Logger.log("App", "播放源=${Session.playSource}, 音质=${Session.quality}, 听歌同步=${Session.syncPlayRecord}")

        // 5. 初始化播放引擎 (解析器返回带真实音质信息的 PlayUrlInfo)
        PlayerEngine.init(this)
        // 音源模式: netease(网易云原始接口) / gdstudio(免费聚合多线路, 自动切换多通道)
        // v4.6.1 免费音源重构: 多线路并发赛马 + 音频流完整性校验 (拦截 30s 试听) + 直链缓存 + 下一首预解析
        fun fetchForSong(song: com.xbfhm.misakamusic.model.Song?, id: Long, source: String, quality: String): suspend () -> com.xbfhm.misakamusic.model.PlayUrlInfo? = {
            if (source == "gdstudio" && song != null) {
                com.xbfhm.misakamusic.net.FreeMusicResolver.resolve(this, song, quality)
            } else {
                // 官方接口优先; 遇到无版权灰歌或接口失败时自动走免费多线路兜底, 减少灰歌切歌失败
                NeteaseApi.resolvePlayUrl(this, id) ?: song?.let {
                    com.xbfhm.misakamusic.net.FreeMusicResolver.resolve(this, it, quality)
                }
            }
        }
        PlayerEngine.urlResolver = { id ->
            val source = Session.playSource
            val quality = Session.quality
            val target = PlayerEngine.queue().firstOrNull { it.id == id }
                ?: PlayerEngine.currentSong()?.takeIf { it.id == id }
            val info = PlayUrlCache.resolve(source, quality, id, fetchForSong(target, id, source, quality))
            if (info != null) {
                // 当前曲目解析成功后, 悄悄把「下一首」的直链也解析好 -> 切歌接近秒开
                runCatching {
                    val q = PlayerEngine.queue()
                    val cur = PlayerEngine.currentIndex
                    val nextIdx = when {
                        q.size <= 1 || cur !in q.indices -> -1
                        PlayerEngine.mode == com.xbfhm.misakamusic.player.PlayMode.SHUFFLE -> -1
                        PlayerEngine.mode == com.xbfhm.misakamusic.player.PlayMode.ORDER ->
                            if (cur < q.lastIndex) cur + 1 else -1
                        else -> (cur + 1) % q.size
                    }
                    if (nextIdx in q.indices && nextIdx != cur) {
                        val ns = q[nextIdx]
                        if (ns.id != id) {
                            PlayUrlCache.prefetch(source, quality, ns.id, fetchForSong(ns, ns.id, source, quality))
                        }
                    }
                }
            }
            info
        }
        PlayerEngine.scrobbleStartReporter = { songId, sourceId, durationSec ->
            val info = PlayerEngine.currentPlayInfo
            val br = info?.let { it.actualBr(PlayerEngine.currentSong()?.duration ?: 0L) } ?: 320
            val lv = info?.level?.takeIf { it.isNotBlank() } ?: Session.quality
            val okWeb = runCatching { NeteaseApi.scrobbleStart(this, songId, sourceId) }
                .getOrElse { Logger.error("Scrobble", "weblog startplay 异常", it); false }
            val okNcbl = runCatching { NeteaseApi.ncblUploadPlv(this, songId, sourceId, durationSec, br, lv) }
                .getOrElse { Logger.error("Scrobble", "NCBL PLV 异常", it); false }
            Logger.log("Scrobble", "开始上报结果 songId=$songId: weblog=$okWeb, NCBL_PLV=$okNcbl (br=$br)")
            okWeb || okNcbl
        }
        PlayerEngine.scrobbleReporter = { songId, sourceId, pldSec, durationSec, webPlaySec ->
            // NCBL PLD 负责持续累计听歌时长; weblog play 每次有效播放只发一次负责涨播放次数
            var okPld = true
            var okWeb = true
            if (pldSec > 0) {
                val info = PlayerEngine.currentPlayInfo
                val br = (info?.let { it.actualBr(PlayerEngine.currentSong()?.duration ?: 0L) } ?: 320).coerceAtLeast(64)
                val lv = info?.level?.takeIf { it.isNotBlank() } ?: Session.quality
                okPld = runCatching { NeteaseApi.ncblUploadPld(this, songId, sourceId, pldSec, durationSec, br, lv) }
                    .getOrElse { Logger.error("Scrobble", "NCBL PLD 异常", it); false }
            }
            if (webPlaySec > 0) {
                okWeb = runCatching { NeteaseApi.scrobblePlay(this, songId, sourceId, webPlaySec) }
                    .getOrElse { Logger.error("Scrobble", "weblog play 异常", it); false }
            }
            Logger.log("Scrobble", "结算结果 songId=$songId pld=${pldSec}s($okPld) web=${webPlaySec}s($okWeb)")
            okPld && okWeb
        }
        Logger.log("App", "PlayerEngine 初始化完成, scrobble(weblog + NCBL PLV/PLD) 已绑定")

        // 6. 后台预取匿名 token + 登录态自检
        Thread {
            try {
                NeteaseApi.ensureAnonymous(this)
                Logger.log("App", "匿名 token 检查完成: MUSIC_A=${Session.has("MUSIC_A")}")
            } catch (e: Exception) {
                Logger.log("App", "匿名 token 获取失败: ${e.message}")
            }
            if (Session.isLoggedIn()) {
                try {
                    // 启动时自检一次 Cookie 是否还有效 (失效会清空登录态并在界面提示)
                    val st = kotlinx.coroutines.runBlocking { LoginChecker.check(this@App, force = true) }
                    Logger.log("App", "启动登录态自检: $st")
                } catch (e: Exception) {
                    Logger.log("App", "登录态自检异常: ${e.message}")
                }
            }
        }.start()

        Logger.log("App", "应用启动完成")
    }
}
