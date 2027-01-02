package com.xbfhm.misakamusic.net

import android.content.Context
import com.xbfhm.misakamusic.model.PlayUrlInfo
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 免费聚合多线路解析器 (替代单一 GDStudio 接口):
 *
 * 背景: 旧版只请求 GDStudio 单一域名, 一旦其主站 521/503 宕机, 免费音源就整批无法播放。
 * 现在改为多线路并发赛马 + 音频流完整性校验:
 *  第一阶段 (并发启动, 一般 0.5~1.2s 出结果):
 *   1) 网易云官方接口直取 (用户自己账号有权限时给官方高音质 CDN 直链)
 *   2) Meting 公共解析节点 (默认 320k, 302 跳网易云 CDN, 用不跟随跳转 client 秒取 Location)
 *   3) GDStudio (新旧域名 + 短超时并发兜底, 若服务恢复可直接拿无损)
 *  第二阶段 (第一阶段全部失败才触发, 处理网易云无版权灰歌):
 *   4) 酷我跨源曲库搜索 -> 按歌名/歌手/时长严格匹配 (排除 Live 与铃声版) -> 取免费完整 MP3 直链
 *
 * 试听片段拦截: 所有候选直链在返回前都会发 Range: bytes=0-1 探测 Content-Range 总字节数,
 * 若文件体积明显小于整曲时长对应的体积 (如 4 分钟的歌只有 481KB 的 30 秒 VIP 试听), 直接判失败换线路,
 * 杜绝「播 30 秒自动切下一首」的问题。同时用真实文件大小回填码率, 音质显示更准。
 */
object FreeMusicResolver {

    private const val TAG = "FreeResolver"
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    /** 取 302 跳转地址用: 不跟随重定向, 避免把整段 MP3 下载下来 */
    private val noRedirectClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /** 校验直链可用性与实际文件大小用: 跟随跳转, 但只读头几字节就关闭连接 */
    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun levelFromBr(br: Int, fallback: String): String = when {
        br >= 750 -> "lossless"
        br >= 260 -> "exhigh"
        br >= 165 -> "higher"
        br in 64..164 -> "standard"
        fallback.isNotBlank() -> fallback
        else -> "exhigh"
    }

    /** 整曲最小合理体积估算 (按 128kbps 码率的 42% 兜底, 足以筛掉 30 秒试听片段又不误杀低码率) */
    private fun minFullSize(durationMs: Long): Long {
        if (durationMs < 60_000L) return 180_000L
        return (durationMs / 1000.0 * 16_000.0 * 0.42).toLong()
    }

    /** 只读 8 字节音频头 + Content-Range 总大小, 不下载整首; 通过校验返回 size to br(kbps) */
    private fun probeFullStream(url: String, durationMs: Long): Pair<Long, Int>? {
        val req = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Range", "bytes=0-1")
            .build()
        return try {
            probeClient.newCall(req).execute().use { resp ->
                if (resp.code !in 200..299) return null
                val body = resp.body ?: return null
                val input = body.byteStream()
                val readN = try {
                    input.read(ByteArray(8))
                } finally {
                    runCatching { input.close() }
                }
                if (readN <= 0) return null
                val cr = resp.header("Content-Range")
                val total: Long = when {
                    !cr.isNullOrBlank() && cr.contains('/') ->
                        cr.substringAfterLast('/').trim().toLongOrNull() ?: 0L
                    resp.header("Content-Length") != null ->
                        resp.header("Content-Length")?.toLongOrNull() ?: 0L
                    else -> 0L
                }
                if (total < minFullSize(durationMs)) {
                    Logger.log(TAG, "过滤疑似试听/过短片段: size=$total duration=${durationMs}ms url=${url.take(48)}")
                    return null
                }
                val br = if (durationMs > 10_000L) {
                    ((total * 8L) / (durationMs / 1000L) / 1000L).toInt()
                } else 0
                total to br
            }
        } catch (t: Throwable) {
            Logger.log(TAG, "直链探测失败: ${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    private fun getJson(url: String, referer: String? = null): JSONObject? {
        val b = Request.Builder().url(url).header("User-Agent", UA)
        if (referer != null) b.header("Referer", referer)
        return try {
            noRedirectClient.newCall(b.get().build()).execute().use { resp ->
                if (resp.code != 200) {
                    Logger.log(TAG, "接口 HTTP ${resp.code}: ${url.substringBefore('?')}")
                    return null
                }
                val text = resp.body?.string() ?: return null
                JSONObject(text)
            }
        } catch (t: Throwable) {
            Logger.log(TAG, "接口异常 ${url.substringBefore('?')}: ${t.javaClass.simpleName}")
            null
        }
    }

    // ---------------- 1. 网易云官方直取 ----------------

    private suspend fun fetchOfficial(ctx: Context, song: Song, quality: String): PlayUrlInfo? = withContext(Dispatchers.IO) {
        val info = runCatching { NeteaseApi.songUrlInfo(ctx, song.id, quality) }.getOrNull()
            ?: runCatching { NeteaseApi.songUrlInfo(ctx, song.id, "exhigh") }.getOrNull()
            ?: return@withContext null
        // 先用服务端返回的 size 快速筛掉明显的试听片段, 省一次 Range 探测
        if (info.size in 1 until minFullSize(song.duration)) {
            Logger.log(TAG, "官方接口返回疑似试听片段 (size=${info.size}), 转其他免费线路")
            return@withContext null
        }
        val httpsUrl = if (info.url.startsWith("http://")) "https://" + info.url.removePrefix("http://") else info.url
        val probed = probeFullStream(httpsUrl, song.duration) ?: return@withContext null
        info.copy(
            url = httpsUrl,
            level = levelFromBr(probed.second, info.level),
            br = probed.second.takeIf { it > 0 } ?: info.br,
            size = probed.first,
            source = "netease",
            requested = quality
        )
    }

    // ---------------- 2. Meting 公共解析节点 ----------------

    private suspend fun fetchMeting(song: Song, quality: String): PlayUrlInfo? = withContext(Dispatchers.IO) {
        val api = "https://api.injahow.cn/meting/?type=url&id=${song.id}"
        val req = Request.Builder().url(api).header("User-Agent", UA).get().build()
        val direct = try {
            noRedirectClient.newCall(req).execute().use { resp ->
                when {
                    resp.code in 300..399 -> resp.header("Location")
                    resp.code == 200 -> {
                        val ct = resp.header("Content-Type").orEmpty().lowercase()
                        if (ct.startsWith("audio/") || ct.contains("octet-stream")) api else null
                    }
                    else -> null
                }
            }
        } catch (t: Throwable) {
            null
        } ?: return@withContext null

        val httpsDirect = if (direct.startsWith("http://")) "https://" + direct.removePrefix("http://") else direct
        val probed = probeFullStream(httpsDirect, song.duration) ?: return@withContext null
        val br = if (probed.second > 0) probed.second else 320
        PlayUrlInfo(
            url = httpsDirect,
            level = levelFromBr(br, "exhigh"),
            br = br,
            size = probed.first,
            source = "meting",
            requested = quality
        )
    }

    // ---------------- 3. GDStudio (新旧域名并发, 短超时, 服务恢复时可用) ----------------

    private suspend fun fetchGd(song: Song, quality: String): PlayUrlInfo? = coroutineScope {
        val mainBr = when (quality) {
            "standard" -> 128
            "higher" -> 192
            "lossless", "hires" -> 999
            else -> 320
        }
        val brs = listOf(mainBr, 320, 128).distinct()
        val hosts = listOf("https://music.gdstudio.xyz/api.php", "https://music-api.gdstudio.xyz/api.php")
        val urls = hosts.flatMap { h -> brs.map { br -> h to br } }.map { (host, br) ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(3200) {
                    val j = getJson("$host?types=url&source=netease&id=${song.id}&br=$br")
                    j?.optString("url")?.takeIf { it.isNotBlank() }?.let { it to br }
                }
            }
        }.awaitAll().filterNotNull()
        for ((rawU, br) in urls) {
            val u = if (rawU.startsWith("http://")) "https://" + rawU.removePrefix("http://") else rawU
            val probed = probeFullStream(u, song.duration)
            if (probed != null) {
                val realBr = if (probed.second in 64..1500) probed.second else if (br < 900) br else 0
                return@coroutineScope PlayUrlInfo(
                    url = u,
                    level = levelFromBr(realBr, if (br >= 900) "lossless" else "exhigh"),
                    br = realBr,
                    size = probed.first,
                    source = "gdstudio",
                    requested = quality
                )
            }
        }
        null
    }

    // ---------------- 4. 酷我跨源曲库 (无版权灰歌跨源兜底) ----------------

    private fun normText(s: String): String =
        s.replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", "")
            .replace("&amp;", "&")
            .lowercase()
            .replace(Regex("[\\s\\-—_·・.,，。！!？?~～'\"“”‘’()（）\\[\\]【】]"), "")

    private fun stripBrackets(s: String): String =
        s.replace(Regex("[（(\\[【].*?[)）\\]】]"), "")

    private suspend fun fetchKuwo(song: Song, quality: String): PlayUrlInfo? = withContext(Dispatchers.IO) {
        val artist0 = song.artists.split(Regex("[/、,，]")).firstOrNull()?.trim().orEmpty()
        val query = listOf(song.name, artist0).filter { it.isNotBlank() }.joinToString(" ")
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://www.kuwo.cn/search/searchMusicBykeyWord?vipver=1&client=kt&ft=music&cluster=0" +
            "&strategy=2012&encoding=utf8&rformat=json&mobi=1&issubtitle=1&show_copyright_off=1&pn=0&rn=10&all=$encoded"
        val j = getJson(searchUrl, referer = "https://www.kuwo.cn/") ?: return@withContext null
        val arr = j.optJSONArray("abslist") ?: return@withContext null
        val targetNameFull = normText(song.name)
        val targetNameBase = normText(stripBrackets(song.name))
        val targetArtist = normText(artist0)

        data class Cand(val mid: Long, val score: Int)
        val cands = ArrayList<Cand>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rid = o.optString("MUSICRID", "") // "MUSIC_12345"
            val mid = rid.removePrefix("MUSIC_").toLongOrNull() ?: continue
            val kwName = normText(o.optString("SONGNAME", ""))
            val kwNameBase = normText(stripBrackets(o.optString("SONGNAME", "")))
            val kwArtist = normText(o.optString("ARTIST", ""))
            val kwDurSec = o.opt("DURATION")?.toString()?.toDoubleOrNull()?.toInt() ?: 0
            if (kwName.isBlank()) continue
            val titleMatch = kwName == targetNameFull || kwNameBase == targetNameBase ||
                (targetNameBase.length >= 2 && kwNameBase.contains(targetNameBase)) ||
                (kwNameBase.length >= 2 && targetNameBase.contains(kwNameBase))
            if (!titleMatch) continue
            var score = if (kwName == targetNameFull) 6 else 3
            if (targetArtist.isNotEmpty() && kwArtist.isNotEmpty() &&
                (kwArtist.contains(targetArtist) || targetArtist.contains(kwArtist))
            ) score += 3
            if (song.duration > 0 && kwDurSec > 0) {
                val diffSec = kotlin.math.abs(kwDurSec * 1000 - song.duration) / 1000.0
                when {
                    diffSec <= 2.0 -> score += 5
                    diffSec <= 4.0 -> score += 3
                    diffSec <= 7.0 -> score += 1
                    else -> continue // 时长差太多: Live 版 / 铃声 / 剪辑版, 直接排除
                }
            }
            cands.add(Cand(mid, score))
        }
        if (cands.isEmpty()) {
            Logger.log(TAG, "酷我跨源无匹配结果: ${song.name}")
            return@withContext null
        }
        val top = cands.sortedByDescending { it.score }.distinctBy { it.mid }.take(3)
        Logger.log(TAG, "酷我跨源匹配到 ${top.size} 个候选 mid=${top.map { it.mid }}")

        val playUrls = top.map { c ->
            async(Dispatchers.IO) {
                val pj = getJson(
                    "https://m.kuwo.cn/newh5app/wapi/api/v1/www/music/playUrl?mid=${c.mid}&type=music&httpsStatus=1",
                    referer = "https://m.kuwo.cn/"
                ) ?: return@async null
                val u = pj.optJSONObject("data")?.optString("url").orEmpty()
                if (u.isBlank()) null else u
            }
        }.awaitAll().filterNotNull()

        for (rawU in playUrls) {
            val u = if (rawU.startsWith("http://")) "https://" + rawU.removePrefix("http://") else rawU
            val probed = probeFullStream(u, song.duration)
            if (probed != null) {
                Logger.log(TAG, "酷我跨源解析成功: size=${probed.first} br=${probed.second}kbps")
                return@withContext PlayUrlInfo(
                    url = u,
                    level = levelFromBr(probed.second, "exhigh"),
                    br = probed.second,
                    size = probed.first,
                    source = "kuwo",
                    requested = quality
                )
            }
        }
        null
    }

    /**
     * 免费音源统一解析入口。
     * @param quality 用户当前请求的音质档位
     */
    suspend fun resolve(ctx: Context, song: Song, quality: String): PlayUrlInfo? = coroutineScope {
        val started = System.currentTimeMillis()
        val firstWave = listOf(
            async(Dispatchers.IO) { runCatching { fetchOfficial(ctx, song, quality) }.getOrNull() },
            async(Dispatchers.IO) { runCatching { fetchMeting(song, quality) }.getOrNull() },
            async(Dispatchers.IO) { runCatching { fetchGd(song, quality) }.getOrNull() }
        )
        val deadline = started + 5200L
        for (d in firstWave) {
            val remain = (deadline - System.currentTimeMillis()).coerceIn(120L, 5200L)
            val res = withTimeoutOrNull(remain) { runCatching { d.await() }.getOrNull() }
            if (res != null) {
                firstWave.forEach { it.cancel() }
                Logger.log(TAG, "免费音源命中: 通道=${res.source} 总耗时=${System.currentTimeMillis() - started}ms br=${res.br}kbps")
                return@coroutineScope res
            }
        }
        firstWave.forEach { it.cancel() }
        val kw = withTimeoutOrNull(6500L) {
            runCatching { fetchKuwo(song, quality) }.getOrNull()
        }
        if (kw != null) {
            Logger.log(TAG, "免费跨源兜底命中: 酷我 总耗时=${System.currentTimeMillis() - started}ms")
        } else {
            Logger.log(TAG, "所有免费线路均未找到完整音源: ${song.name} (id=${song.id})")
        }
        kw
    }

    /** 音质自检弹窗 / 详情页统一的音源通道显示文案 */
    fun channelLabel(source: String): String = when (source) {
        "netease" -> "网易云官方接口"
        "kuwo" -> "酷我跨源曲库 (免费完整 MP3)"
        "meting" -> "免费聚合线路 (Meting 320K)"
        "gdstudio" -> "GDStudio 聚合接口"
        "local" -> "本地文件"
        else -> source.ifBlank { "未知" }
    }
}
