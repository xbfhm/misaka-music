package com.xbfhm.misakamusic.net

import android.content.Context
import com.xbfhm.misakamusic.model.PlayUrlInfo
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * GDStudio 开源聚合 API 客户端 (免费音源)
 *
 * 接口: https://music-api.gdstudio.xyz/api.php  (GitHub 开源项目)
 * 特点: 直接复用网易云歌曲 ID 换取直链, 无需登录 / 无需会员即可播放。
 *      因此登录网易云拿到的歌单/我喜欢, 都能用这个免费源播放。
 *
 * 支持 source=netease / joox, 这里固定用 netease 以复用歌曲 ID。
 *
 * v4.6 解析提速:
 *  - 旧版按音质档次「串行」逐个试, 320 无资源时要等 320 返回/超时, 再等 192, 再等 128,
 *    最差情况是 3 次请求耗时相加 (十几秒);
 *  - 现改为所有档位「并发」探测, 再按 320→192→128 的优先级取第一个成功结果,
 *    总耗时约等于最慢那一次请求 (≈ 1 次 RTT);
 *  - 单次请求单独限制 9 秒超时, 避免某一个档位卡死拖住整首歌;
 *  - 直链结果再经 [PlayUrlCache] 缓存 + 下一首预解析, 重复播放 / 切歌基本秒开。
 */
object GdApi {

    private const val BASE = "https://music-api.gdstudio.xyz/api.php"

    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Mobile Safari/537.36"

    /** 复用同一连接池/线程池, 但把超时收紧到 9s: 单个档位卡住不会拖累整次解析 */
    private val fastClient: OkHttpClient by lazy {
        Http.client.newBuilder()
            .callTimeout(9, TimeUnit.SECONDS)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 按 App 音质偏好映射到 GDStudio 的 br 参数。
     * GDStudio 常用档位: 999(无损/FLAC) / 320 / 192 / 128
     */
    private fun qualityOrder(quality: String): List<String> = when (quality) {
        "standard" -> listOf("128", "192", "320")
        "higher" -> listOf("192", "320", "128")
        "lossless", "hires" -> listOf("999", "320", "192", "128")
        else -> listOf("320", "192", "128")
    }

    /** br 数值 -> 网易云等价档位 (用于和设置里的档位比较) */
    private fun levelOf(br: Int): String = when {
        br >= 900 -> "lossless"
        br >= 300 -> "exhigh"
        br >= 180 -> "higher"
        else -> "standard"
    }

    /**
     * 解析可播放直链:
     * 1) 并发探测所有候选档位, 按优先级取第一个非空结果;
     * 2) 优先级高的档位先返回成功就立即取消其余探测 (不浪费流量);
     * 3) 全部失败返回 null。
     */
    suspend fun resolvePlayUrl(ctx: Context, id: Long, quality: String): PlayUrlInfo? = coroutineScope {
        val start = System.currentTimeMillis()
        val order = qualityOrder(quality)
        val probes = order.map { br ->
            async(Dispatchers.IO) {
                try {
                    fetchUrl(id, br, quality)
                } catch (e: Exception) {
                    Logger.log("GdApi", "获取直链失败 id=$id br=$br: ${e.message}")
                    null
                }
            }
        }
        var found: PlayUrlInfo? = null
        for (p in probes) {
            val info = try {
                p.await()
            } catch (_: Exception) {
                null
            }
            if (info != null) {
                found = info
                break
            }
        }
        probes.forEach { it.cancel() }
        val cost = System.currentTimeMillis() - start
        if (found != null) {
            Logger.log("GdApi", "免费源解析成功 id=$id br=${found.br} 档位=${found.level} 耗时=${cost}ms")
        } else {
            Logger.log("GdApi", "免费源无可用直链 id=$id (${cost}ms, 已并发尝试 $order)")
        }
        found
    }

    /** 单次请求: types=url&source=netease&id=xx&br=xx -> {"url":"...","br":320,"size":...} */
    private fun fetchUrl(id: Long, br: String, requested: String): PlayUrlInfo? {
        val url = "$BASE?types=url&source=netease&id=$id&br=$br"
        val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
        val body = fastClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string() ?: ""
        }
        val j = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        // 无版权/无资源时会返回 url 为空字符串或 null
        val real = j.optString("url", "")
        if (real.isBlank()) return null
        val realBr = j.optInt("br", br.toIntOrNull() ?: 0)
        return PlayUrlInfo(
            url = real,
            level = levelOf(realBr),
            br = realBr,
            size = j.optLong("size", 0L),
            source = "gdstudio",
            requested = requested
        )
    }
}
