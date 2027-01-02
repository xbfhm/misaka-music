package com.xbfhm.misakamusic.net

import com.xbfhm.misakamusic.model.PlayUrlInfo
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * 播放直链缓存 (v4.6 解析提速核心):
 *
 * 1. 命中缓存直接返回 —— 重复播放同一首、上一首/下一首来回切、循环单曲都不用再打接口;
 * 2. single-flight —— 同一首歌被并发请求 (如预解析 + 用户马上点播) 只发一次请求;
 * 3. 下一首预解析 —— 当前曲目开播后后台悄悄提前解析下一首, 切歌时直接命中缓存, 接近「秒切」;
 * 4. TTL 8 分钟 —— 网易云/GDStudio 直链有效期约 20 分钟, 8 分钟足够安全, 过期自动重新解析。
 */
object PlayUrlCache {

    private const val TTL_MS = 8 * 60 * 1000L

    private data class Entry(val info: PlayUrlInfo, val at: Long)

    private val map = ConcurrentHashMap<String, Entry>()
    private val inflight = ConcurrentHashMap<String, Deferred<PlayUrlInfo?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun key(source: String, quality: String, id: Long) = "$source|$quality|$id"

    private fun fresh(k: String): PlayUrlInfo? {
        val e = map[k] ?: return null
        if (System.currentTimeMillis() - e.at > TTL_MS) {
            map.remove(k, e)
            return null
        }
        return e.info
    }

    /** 同步探测缓存 (不触发网络请求), 用于日志/自检判断是否预热命中 */
    fun peek(source: String, quality: String, id: Long): PlayUrlInfo? = fresh(key(source, quality, id))

    /**
     * 解析直链: 先查缓存, 未命中时合并并发请求, 成功后写入缓存。
     * @param fetcher 真正的网络解析逻辑 (GdApi / NeteaseApi)
     */
    suspend fun resolve(
        source: String,
        quality: String,
        id: Long,
        fetcher: suspend () -> PlayUrlInfo?
    ): PlayUrlInfo? {
        val k = key(source, quality, id)
        fresh(k)?.let { return it }

        val mine = scope.async {
            runCatching { fetcher() }.getOrNull()
        }
        val existing = inflight.putIfAbsent(k, mine)
        val job = if (existing != null) {
            mine.cancel()
            existing
        } else {
            mine
        }
        val info = try {
            job.await()
        } catch (t: Throwable) {
            null
        } finally {
            inflight.remove(k, job)
        }
        if (info != null && info.url.isNotBlank()) {
            map[k] = Entry(info, System.currentTimeMillis())
            if (existing == null) Logger.log("PlayUrlCache", "直链已缓存 $k (${info.source}/${info.level})")
        }
        return info
    }

    /** 后台预解析 (不阻塞调用方), 已缓存或正在解析则直接跳过 */
    fun prefetch(source: String, quality: String, id: Long, fetcher: suspend () -> PlayUrlInfo?) {
        val k = key(source, quality, id)
        if (fresh(k) != null || inflight.containsKey(k)) return
        scope.launch {
            val start = System.currentTimeMillis()
            resolve(source, quality, id, fetcher)
            Logger.log("PlayUrlCache", "预解析完成 $k 耗时=${System.currentTimeMillis() - start}ms")
        }
    }

    /** 清空缓存 (退出登录 / 切换音乐源时可调用) */
    fun clear() {
        map.clear()
    }
}
