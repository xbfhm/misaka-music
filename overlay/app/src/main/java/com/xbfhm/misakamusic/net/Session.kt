package com.xbfhm.misakamusic.net

import android.content.Context
import com.xbfhm.misakamusic.util.Logger

/**
 * 登录会话: cookie 持久化 + 用户资料
 *
 * ★ 安全说明 (v4.0.0 安全审查)：
 *   MUSIC_U 等价于账号密码, 因此 cookie 串**不再明文落盘**:
 *   优先用 [SessionCrypto] (Android Keystore 里的 AES-256-GCM 密钥) 加密后存入
 *   `cookies_enc`; 只有当 Keystore 不可用时才回退旧明文键 `cookies`(并会在下次
 *   保存时再次尝试加密)。旧版本升级上来时自动迁移并删除明文。
 *
 * ★ v4.2.0 扫码登录修复：
 *   - 所有 cookie 读写加锁: 轮询线程 / 网络线程 / 主线程会并发改 cookie,
 *     以前 LinkedHashMap 无锁并发修改可能直接抛 ConcurrentModificationException;
 *   - 新增 [parseCookiePairs] / [absorbCookieString] 统一解析:
 *     支持 `Cookie:` 前缀、多行 Set-Cookie、自动丢弃 Path/Domain/Expires 等属性,
 *     不会再把属性当 cookie 存进会话;
 *   - 新增 [snapshot] / [restore]: 新登录校验失败时恢复旧登录态, 不再「一失败就清空」;
 *   - [clearLogin] 只清登录凭据, 保留设备身份 cookie (设备指纹不因退出登录而变化)。
 */
object Session {
    private const val PREFS = "session"
    private const val KEY_COOKIES_ENC = "cookies_enc"
    private const val KEY_COOKIES_RAW = "cookies"
    private lateinit var appCtx: Context
    private val cookies = LinkedHashMap<String, String>()

    /** 只属于「登录态」的 cookie, 退出登录/失效时仅清这些 */
    private val AUTH_COOKIE_KEYS = listOf("MUSIC_U", "MUSIC_A", "__csrf", "NMTID")

    /** Set-Cookie / 粘贴文本 里不是 cookie 的属性名 (小写) */
    private val COOKIE_ATTRS = setOf(
        "path", "domain", "expires", "max-age", "httponly", "secure", "samesite",
        "priority", "partitioned", "version", "comment"
    )

    @Synchronized
    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        load()
        ensureDeviceCookies()
    }

    private fun prefs() = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load() {
        cookies.clear()
        val enc = prefs().getString(KEY_COOKIES_ENC, null)
        if (enc != null) {
            val plain = SessionCrypto.decrypt(enc)
            if (plain != null) {
                cookies.putAll(parseCookiePairs(plain))
                return
            }
            Logger.log("Session", "登录态解密失败, 尝试回退明文")
        }
        val raw = prefs().getString(KEY_COOKIES_RAW, null) ?: return
        cookies.putAll(parseCookiePairs(raw))
        // 迁移: 旧明文 -> 密文, 并立刻删掉明文键
        save()
    }

    /**
     * 把任意形式的 cookie 文本解析成 key -> value:
     *  - `a=1; b=2` (请求头 Cookie 串)
     *  - 多行 `Set-Cookie: MUSIC_U=...; Path=/; HttpOnly`
     *  - 带 `Cookie:` 前缀、带引号的值
     *  - 自动忽略 Path / Domain / Expires / Max-Age 等属性
     */
    fun parseCookiePairs(raw: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (raw.isBlank()) return out
        // Set-Cookie 一行一条的情况: 先把换行当成分隔符
        val lines = raw.replace("\r", "\n").split('\n')
        for (rawLine in lines) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            // 去掉 "Cookie:" / "Set-Cookie:" 前缀 (大小写不敏感)
            val colon = line.indexOf(':')
            if (colon in 1..11) {
                val prefix = line.substring(0, colon).trim().lowercase()
                if (prefix == "cookie" || prefix == "set-cookie") {
                    line = line.substring(colon + 1).trim()
                }
            }
            for (part in line.split(';')) {
                val t = part.trim()
                if (t.isEmpty()) continue
                val i = t.indexOf('=')
                if (i <= 0) continue
                val k = t.substring(0, i).trim()
                if (k.isEmpty() || k.lowercase() in COOKIE_ATTRS) continue
                val v = t.substring(i + 1).trim().removeSurrounding("\"")
                // 空值不覆盖已有值
                if (v.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    private fun serialized(): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    @Synchronized
    private fun save() {
        val plain = serialized()
        val enc = SessionCrypto.encrypt(plain)
        val e = prefs().edit()
        if (enc != null) {
            e.putString(KEY_COOKIES_ENC, enc)
            e.remove(KEY_COOKIES_RAW)
        } else {
            // 兜底: Keystore 不可用时仍可正常登录, 只是没有加密保护
            e.putString(KEY_COOKIES_RAW, plain)
            e.remove(KEY_COOKIES_ENC)
        }
        e.apply()
    }

    /** 补充设备相关 cookie (对齐 request.js processCookieObject) */
    @Synchronized
    private fun ensureDeviceCookies() {
        var changed = false
        if (!cookies.containsKey("_ntes_nuid")) {
            cookies["_ntes_nuid"] = randomHex(32)
            changed = true
        }
        if (!cookies.containsKey("os")) { cookies["os"] = Device.OS; changed = true }
        if (!cookies.containsKey("osver")) { cookies["osver"] = Device.OSVER; changed = true }
        if (!cookies.containsKey("appver")) { cookies["appver"] = Device.APPV; changed = true }
        if (!cookies.containsKey("channel")) { cookies["channel"] = Device.CHANNEL; changed = true }
        if (!cookies.containsKey("WEVNSM")) { cookies["WEVNSM"] = "1.0.0"; changed = true }
        if (!cookies.containsKey("__remember_me")) { cookies["__remember_me"] = "true"; changed = true }
        if (!cookies.containsKey("deviceId")) {
            cookies["deviceId"] = Device.id(appCtx)
            changed = true
        }
        if (!cookies.containsKey("WNMCID")) {
            val chars = "abcdefghijklmnopqrstuvwxyz"
            val sb = StringBuilder(6)
            repeat(6) { sb.append(chars[(Math.random() * 26).toInt()]) }
            cookies["WNMCID"] = "${sb}.${System.currentTimeMillis()}.01.0"
            changed = true
        }
        if (changed) save()
    }

    private fun randomHex(len: Int): String {
        val chars = "0123456789abcdef"
        val sb = StringBuilder(len)
        repeat(len) { sb.append(chars[(Math.random() * 16).toInt()]) }
        return sb.toString()
    }

    /** 从 Set-Cookie 或响应体 cookie 字段吸收 (批量, 只落盘一次) */
    @Synchronized
    fun absorbCookieString(str: String) {
        val parsed = parseCookiePairs(str)
        if (parsed.isEmpty()) return
        cookies.putAll(parsed)
        save()
    }

    /** 批量写入并只加密落盘一次 (avoid per-cookie Keystore 调用) */
    @Synchronized
    fun putAll(map: Map<String, String>) {
        if (map.isEmpty()) return
        cookies.putAll(map)
        save()
    }

    /** 当前会话快照 (用于新登录校验失败时回滚, 避免误伤旧登录态) */
    @Synchronized
    fun snapshot(): Map<String, String> = LinkedHashMap(cookies)

    /** 恢复到快照 (新登录失败时调用; 会清除这次尝试写入的临时 cookie) */
    @Synchronized
    fun restore(snapshot: Map<String, String>) {
        cookies.clear()
        cookies.putAll(snapshot)
        save()
    }

    /**
     * 内置网页登录成功后把 WebView 的 cookie 并入会话。
     *
     * 网页版登录下来的 cookie 里 `os/osver/appver/channel/deviceId` 是**浏览器身份**,
     * 直接拿去请求 eapi 会被服务端当成「异常客户端」。所以这里保留登录态字段
     * (MUSIC_U / __csrf / MUSIC_A / NMTID 等), 把设备身份字段强制换成本机 App 的。
     */
    @Synchronized
    fun absorbWebCookies(raw: String) {
        absorbCookieString(raw)
        normalizeDeviceCookies()
    }

    /** 把 eapi 需要的设备身份字段强制对齐本机 App (网页登录后必须调用一次) */
    @Synchronized
    fun normalizeDeviceCookies() {
        cookies["os"] = Device.OS
        cookies["osver"] = Device.OSVER
        cookies["appver"] = Device.APPV
        cookies["channel"] = Device.CHANNEL
        cookies["deviceId"] = Device.id(appCtx)
        if (!cookies.containsKey("_ntes_nuid")) cookies["_ntes_nuid"] = randomHex(32)
        if (!cookies.containsKey("WEVNSM")) cookies["WEVNSM"] = "1.0.0"
        save()
    }

    @Synchronized
    fun put(key: String, value: String) {
        cookies[key] = value
        save()
    }

    @Synchronized
    fun get(key: String): String? = cookies[key]

    @Synchronized
    fun has(key: String): Boolean = !cookies[key].isNullOrEmpty()

    @Synchronized
    fun cookieHeader(): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /**
     * 网页播放器身份 cookie (os=osx)。
     * ★ 听歌记录/听歌时长上报 (weblog) 是网页播放器统计口径:
     *   cookie 里 os 必须是 osx, 服务端才会把这次播放计入「听歌排行 / 听歌时长」。
     *   App 默认 os=android (eapi 通道), 直接上报会被网页口径忽略。
     */
    @Synchronized
    fun cookieHeaderWeb(): String =
        cookies.entries.joinToString("; ") { (k, v) -> if (k == "os") "os=osx" else "$k=$v" }

    @Synchronized
    fun isLoggedIn(): Boolean = has("MUSIC_U")

    /** 读取单个 cookie 值 (NCBL 上报需要逐个取) */
    @Synchronized
    fun cookieValue(key: String): String = cookies[key] ?: ""

    /**
     * 退出登录 / 登录态确认失效: 只清登录凭据与用户资料, 保留设备身份 cookie。
     * 这样重新登录时设备指纹保持一致, 不会因为「换了一台设备」触发风控。
     */
    @Synchronized
    fun clearLogin() {
        AUTH_COOKIE_KEYS.forEach { cookies.remove(it) }
        save()
        prefs().edit()
            .remove("nickname")
            .remove("avatar")
            .remove("uid")
            .apply()
        clearWebViewCookies()
    }

    /**
     * 清空 WebView 里残留的网易云 cookie。
     * 退出登录时不清的话, 再打开「网页登录」会直接是已登录状态 (旧会话被复用)。
     */
    fun clearWebViewCookies() {
        try {
            val cm = android.webkit.CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        } catch (_: Throwable) {
            // WebView 未初始化 / 某些 ROM 限制, 忽略
        }
    }

    // ---- 用户资料 ----
    var nickname: String
        get() = prefs().getString("nickname", "") ?: ""
        set(v) { prefs().edit().putString("nickname", v).apply() }

    var avatar: String
        get() = prefs().getString("avatar", "") ?: ""
        set(v) { prefs().edit().putString("avatar", v).apply() }

    var uid: Long
        get() = prefs().getLong("uid", 0)
        set(v) { prefs().edit().putLong("uid", v).apply() }

    // ---- 音质偏好: standard/higher/exhigh/lossless/hires ----
    var quality: String
        get() = prefs().getString("quality", "exhigh") ?: "exhigh"
        set(v) { prefs().edit().putString("quality", v).apply() }

    // ---- 默认播放源: netease(网易云原始接口) / gdstudio(GDStudio 免费聚合接口) ----
    var playSource: String
        get() = prefs().getString("play_source", "netease") ?: "netease"
        set(v) { prefs().edit().putString("play_source", v).apply() }

    // ---- 听歌记录同步 (上报到网易云: 听歌记录 / 听歌排行 / 听歌时长), 默认开 ----
    var syncPlayRecord: Boolean
        get() = prefs().getBoolean("sync_play_record", true)
        set(v) { prefs().edit().putBoolean("sync_play_record", v).apply() }

    // ---- 自建 NeteaseCloudMusicApi 反代地址 (空 = 官方接口直连, 更安全; 反代会收到 Cookie, 只填自己搭建的) ----
    var ncmProxyUrl: String
        get() = prefs().getString("ncm_proxy_url", "") ?: ""
        set(v) { prefs().edit().putString("ncm_proxy_url", v.trim()).apply() }

    // ---- 「我喜欢的音乐」歌单 id: 听歌上报时作为 sourceId 兜底 ----
    var likedPlaylistId: Long
        get() = prefs().getLong("liked_playlist_id", 0L)
        set(v) { prefs().edit().putLong("liked_playlist_id", v).apply() }

    // ---- 最近一次同步时间 ----
    var lastSyncRequestAt: Long = 0L

    var lastSyncTime: Long
        get() = prefs().getLong("last_sync_time", 0L)
        set(v) { prefs().edit().putLong("last_sync_time", v).apply() }

    // ---- 最近一次上报是否因登录态失效而失败 (301) ----
    var lastSyncAuthFail: Boolean
        get() = prefs().getBoolean("last_sync_auth_fail", false)
        set(v) { prefs().edit().putBoolean("last_sync_auth_fail", v).apply() }

    // ---- 我喜欢的音乐 id 缓存 (登录后加载, 用于判断收藏状态) ----
    private val likedIdsCache = mutableSetOf<Long>()
    var likedLoaded = false
        private set

    @Synchronized
    fun isLiked(id: Long): Boolean = id in likedIdsCache

    @Synchronized
    fun setLiked(id: Long, liked: Boolean) {
        if (liked) likedIdsCache.add(id) else likedIdsCache.remove(id)
    }

    @Synchronized
    fun setLikedIds(ids: Collection<Long>) {
        likedIdsCache.clear()
        likedIdsCache.addAll(ids)
        likedLoaded = true
    }

    @Synchronized
    fun clearLiked() {
        likedIdsCache.clear()
        likedLoaded = false
    }

    // ---- 本地收藏 (未登录时收藏歌曲) ----
    fun localLiked(): MutableSet<String> =
        prefs().getStringSet("local_liked", emptySet())?.toMutableSet() ?: mutableSetOf()

    fun isLocalLiked(id: Long): Boolean = localLiked().contains(id.toString())

    fun toggleLocalLiked(id: Long): Boolean {
        val set = localLiked()
        val key = id.toString()
        val liked = if (set.contains(key)) { set.remove(key); false } else { set.add(key); true }
        prefs().edit().putStringSet("local_liked", set).apply()
        return liked
    }
}