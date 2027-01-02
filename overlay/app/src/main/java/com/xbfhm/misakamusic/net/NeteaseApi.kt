package com.xbfhm.misakamusic.net

import kotlinx.coroutines.async

import android.content.Context
import android.os.Build
import com.xbfhm.misakamusic.crypto.NeteaseCrypto
import com.xbfhm.misakamusic.model.PlayRecordSummary
import com.xbfhm.misakamusic.model.PlayUrlInfo
import com.xbfhm.misakamusic.model.Playlist
import com.xbfhm.misakamusic.model.Song
import com.xbfhm.misakamusic.model.User
import com.xbfhm.misakamusic.util.Logger
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 网易云音乐 API 客户端 (独立实现, 无需服务器)
 * 加密/接口路径 对齐 NeteaseCloudMusicApi 4.32.0
 */
object NeteaseApi {

    private const val DOMAIN = "https://music.163.com"
    private const val API_DOMAIN = "https://interface.music.163.com"
    private const val UA_WEAPI = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"

    private fun uaApi(): String {
        return "NeteaseMusic/${Device.APPV}(${Device.VERSION_CODE});Dalvik/2.1.0 (Linux; U; Android ${Device.OSVER}; ${Device.MOBILE_NAME} Build/${Build.DISPLAY ?: "UKQ1.230804.001"})"
    }

    // ================= 加密请求底层 =================

    private fun buildEapiHeader(ctx: Context): JSONObject {
        val h = JSONObject()
        h.put("osver", Device.OSVER)
        h.put("deviceId", Device.id(ctx))
        h.put("os", Device.OS)
        h.put("appver", Device.APPV)
        h.put("versioncode", Device.VERSION_CODE)
        h.put("mobilename", Device.MOBILE_NAME)
        h.put("buildver", System.currentTimeMillis().toString().substring(0, 10))
        h.put("resolution", Device.RESOLUTION)
        h.put("__csrf", Session.get("__csrf") ?: "")
        h.put("channel", Device.CHANNEL)
        h.put("requestId", System.currentTimeMillis().toString() + "_" + (Math.random() * 1000).toInt().toString().padStart(4, '0'))
        Session.get("MUSIC_U")?.takeIf { it.isNotEmpty() }?.let { h.put("MUSIC_U", it) }
        Session.get("MUSIC_A")?.takeIf { it.isNotEmpty() }?.let { h.put("MUSIC_A", it) }
        return h
    }

    private fun eapiCookie(ctx: Context): String {
        val h = buildEapiHeader(ctx)
        val parts = ArrayList<String>()
        val it = h.keys()
        while (it.hasNext()) {
            val k = it.next()
            parts.add(URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(h.getString(k), "UTF-8"))
        }
        return parts.joinToString("; ")
    }

    /** Set-Cookie 里的属性字段 (不是 cookie 本体) */
    private val COOKIE_ATTRS = setOf(
        "path", "domain", "expires", "max-age", "httponly", "secure", "samesite",
        "priority", "partitioned", "version"
    )

    private fun handleSetCookies(resp: Http.Resp) {
        if (resp.setCookies.isEmpty()) return
        val pairs = LinkedHashMap<String, String>()
        resp.setCookies.forEach { sc ->
            val pair = sc.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = pair.substring(0, eq).trim()
                val v = pair.substring(eq + 1).trim().removeSurrounding("\"")
                if (k.isNotEmpty() && v.isNotEmpty() && k.lowercase() !in COOKIE_ATTRS) {
                    pairs[k] = v
                }
            }
        }
        // 一次写入 + 一次加密落盘 (Set-Cookie 多的时候不再每条都走 Keystore)
        Session.putAll(pairs)
    }

    /** 把一次响应的 Set-Cookie + 响应体 cookie 字段汇总成 k=v 串 (不写入会话) */
    private fun collectCookieString(resp: Http.Resp, j: JSONObject): String {
        val pairs = LinkedHashMap<String, String>()
        resp.setCookies.forEach { sc ->
            val pair = sc.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = pair.substring(0, eq).trim()
                val v = pair.substring(eq + 1).trim().removeSurrounding("\"")
                if (k.isNotEmpty() && v.isNotEmpty() && k.lowercase() !in COOKIE_ATTRS) {
                    pairs[k] = v
                }
            }
        }
        val bodyCookie = j.optString("cookie", "")
        if (bodyCookie.isNotBlank()) pairs.putAll(Session.parseCookiePairs(bodyCookie))
        if (pairs.isEmpty()) return ""
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun parseObj(resp: Http.Resp): JSONObject {
        handleSetCookies(resp)
        return try {
            JSONObject(resp.body)
        } catch (e: Exception) {
            JSONObject().put("code", if (resp.httpCode in 200..299) -1 else resp.httpCode)
                .put("message", "服务器返回非 JSON (HTTP ${resp.httpCode}): ${resp.body.take(60)}")
        }
    }

    /** 业务非 200 写 WARN 日志; 扫码轮询 (801 等待/802 已扫) 属于正常流程, 不刷屏 */
    private fun logBizCode(uri: String, j: JSONObject) {
        val code = j.optInt("code", -1)
        if (code == 200) return
        if (uri.contains("qrcode") || uri.contains("unikey")) return
        val msg = Logger.redact(j.optString("msg", j.optString("message", ""))).take(80)
        if (code == 301) {
            Logger.warn("API", "$uri 返回 301（未登录/登录态失效）")
        } else {
            Logger.warn("API", "$uri -> code=$code $msg")
        }
    }

    private fun callWeapi(ctx: Context, uri: String, data: JSONObject): JSONObject {
        val payload = JSONObject(data.toString())
        Session.get("__csrf")?.takeIf { it.isNotEmpty() }?.let { payload.put("csrf_token", it) }
        val (params, encSecKey) = NeteaseCrypto.weapi(payload.toString())
        val resp = Http.postForm(
            DOMAIN + "/weapi/" + uri.removePrefix("/api/"),
            mapOf("params" to params, "encSecKey" to encSecKey),
            Session.cookieHeader(),
            mapOf("Referer" to DOMAIN, "User-Agent" to UA_WEAPI)
        )
        return parseObj(resp).also { logBizCode(uri, it) }
    }

    /**
     * 网页版身份的 weapi 请求: cookie 里 os=osx + 桌面浏览器 UA / Referer。
     * 扫码登录、网页播放器接口都要用这个身份, 否则服务端会把它当作 App 客户端通道。
     */
    private fun callWeapiWeb(ctx: Context, uri: String, data: JSONObject): JSONObject {
        val payload = JSONObject(data.toString())
        Session.get("__csrf")?.takeIf { it.isNotEmpty() }?.let { payload.put("csrf_token", it) }
        val (params, encSecKey) = NeteaseCrypto.weapi(payload.toString())
        val resp = Http.postForm(
            DOMAIN + "/weapi/" + uri.removePrefix("/api/"),
            mapOf("params" to params, "encSecKey" to encSecKey),
            Session.cookieHeaderWeb(),
            mapOf(
                "Referer" to "$DOMAIN/",
                "Origin" to DOMAIN,
                "User-Agent" to UA_WEB
            )
        )
        return parseObj(resp).also { logBizCode(uri, it) }
    }

    private fun callEapi(ctx: Context, uri: String, data: JSONObject): JSONObject {
        val payload = JSONObject(data.toString())
        payload.put("header", buildEapiHeader(ctx))
        val params = NeteaseCrypto.eapi(uri, payload.toString())
        val resp = Http.postForm(
            API_DOMAIN + "/eapi/" + uri.removePrefix("/api/"),
            mapOf("params" to params),
            eapiCookie(ctx),
            mapOf("User-Agent" to uaApi())
        )
        return parseObj(resp).also { logBizCode(uri, it) }
    }

    // ================= 登录 =================

    /** 网页版 UA: 和 music.163.com 网页登录页保持一致 */
    private const val UA_WEB =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private fun cloudmusicDllEncodeId(id: String): String {
        val key = "3go8&\$8*3*3h0k(2)2"
        val sb = StringBuilder()
        for (i in id.indices) {
            sb.append((id[i].code xor key[i % key.length].code).toChar())
        }
        val md = java.security.MessageDigest.getInstance("MD5")
        return android.util.Base64.encodeToString(
            md.digest(sb.toString().toByteArray(Charsets.UTF_8)),
            android.util.Base64.NO_WRAP
        )
    }

    fun registerAnonymous(ctx: Context): Boolean {
        return try {
            val deviceId = Device.id(ctx)
            val encoded = android.util.Base64.encodeToString(
                "$deviceId ${cloudmusicDllEncodeId(deviceId)}".toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP
            )
            val j = callWeapi(ctx, "/api/register/anonimous", JSONObject().put("username", encoded))
            if (!Session.has("MUSIC_A")) {
                j.optString("token", "").takeIf { it.isNotBlank() }?.let { Session.put("MUSIC_A", it) }
            }
            Session.has("MUSIC_A")
        } catch (_: Exception) {
            false
        }
    }

    fun ensureAnonymous(ctx: Context) {
        if (Session.isLoggedIn()) return
        if (Session.has("MUSIC_A")) return
        registerAnonymous(ctx)
    }

    /**
     * 获取「网易云网页版 / PC 版」扫码登录的 unikey。
     *
     * 和 music.163.com 网页登录页**完全同一条请求**:
     *   POST https://music.163.com/weapi/login/qrcode/unikey  { type: 1, noCheckToken: true }
     * 二维码内容固定为 `https://music.163.com/login?codekey=<unikey>`。
     * 手机网易云音乐 App「扫一扫」扫码并点确认后, 手机端授权的是**网页版登录**,
     * 轮询 803 时服务端会在 Set-Cookie 里下发 MUSIC_U —— 手机扫码即可完成 Cookie 登录。
     *
     * 旧版本用的是未加密的 GET /api/login/qrcode/unikey, 并不是网页前端真正调用的接口,
     * 线上经常返回 code=-460/200 但拿不到 unikey, 所以这里改成真正的 weapi 通道。
     */
    fun qrKeyWeb(ctx: Context): String {
        // ① 真正的网页(weapi)通道 —— 与网页登录页同源
        try {
            val j = callWeapiWeb(ctx, "/api/login/qrcode/unikey", JSONObject()
                .put("type", 1)
                .put("noCheckToken", true))
            val inner = j.optJSONObject("data")
            val key = inner?.optString("unikey", "")?.takeIf { it.isNotEmpty() }
                ?: j.optString("unikey", "")
            Logger.log("Login", "qrKeyWeb(weapi) code=${j.optInt("code", -1)} key=${if (key.isEmpty()) "空" else "OK"}")
            if (key.isNotEmpty()) return key
        } catch (e: Exception) {
            Logger.log("Login", "qrKeyWeb(weapi) 异常: ${e.message}")
        }
        // ② 兼容回退: 早期网页明文接口
        return try {
            val resp = Http.get(
                "$DOMAIN/api/login/qrcode/unikey?type=1",
                Session.cookieHeaderWeb(),
                mapOf("User-Agent" to UA_WEB, "Referer" to "$DOMAIN/")
            )
            val j = parseObj(resp)
            val key = j.optString("unikey", "")
            Logger.log("Login", "qrKeyWeb(plain) code=${j.optInt("code", -1)} key=${if (key.isEmpty()) "空" else "OK"}")
            key
        } catch (e: Exception) {
            Logger.log("Login", "qrKeyWeb(plain) 异常: ${e.message}")
            ""
        }
    }

    /**
     * 获取 eapi 通道的 unikey (v3.9.0 的旧通道, 保留作兜底)。
     * @param type 3 = 网页版扫码登录, 1 = 兼容回退
     */
    fun qrKey(ctx: Context, type: Int = 3): String {
        ensureAnonymous(ctx)
        val j = callEapi(ctx, "/api/login/qrcode/unikey", JSONObject().put("type", type))
        val inner = j.optJSONObject("data")
        val key = inner?.optString("unikey", "")?.takeIf { it.isNotEmpty() }
            ?: j.optString("unikey", "")
        Logger.log("Login", "qrKey(type=$type) code=${j.optInt("code", -1)} key=${if (key.isEmpty()) "空" else "OK"}")
        return key
    }

    /** eapi 轮询扫码状态: 800 过期 / 801 等待扫码 / 802 已扫码待确认 / 803 成功(回传 MUSIC_U) */
    fun qrCheck(ctx: Context, key: String, type: Int = 3): JSONObject {
        return callEapi(ctx, "/api/login/qrcode/client/login",
            JSONObject().put("key", key).put("type", type))
    }

    /** 扫码轮询结果: json = 业务状态, cookies = 本次响应里拿到的登录态 (k=v; k=v) */
    data class QrPoll(val json: JSONObject, val cookies: String)

    /**
     * 网页通道轮询: 800 过期 / 801 待扫码 / 802 已扫码待确认 / 803 成功。
     *
     * ★ 与网页登录页同源的 weapi 接口:
     *     POST https://music.163.com/weapi/login/qrcode/client/login
     *     { type: 1, noCheckToken: true, key: <unikey> }
     *   803 的登录态在 **Set-Cookie 响应头** 里 (旧实现丢了 setCookies, 所以「扫码成功
     *   但登录失败」)。这里同时收集 Set-Cookie 与响应体里的 cookie 字段一起返回。
     *
     * 网络失败/接口不可用时回退早期网页明文 GET 接口; 都失败返回 null。
     */
    fun qrCheckWeb(ctx: Context, key: String): QrPoll? {
        // ① 真正的网页(weapi)通道
        try {
            val payload = JSONObject()
                .put("type", 1)
                .put("noCheckToken", true)
                .put("key", key)
            Session.get("__csrf")?.takeIf { it.isNotEmpty() }?.let { payload.put("csrf_token", it) }
            val (params, encSecKey) = NeteaseCrypto.weapi(payload.toString())
            val resp = Http.postForm(
                "$DOMAIN/weapi/login/qrcode/client/login",
                mapOf("params" to params, "encSecKey" to encSecKey),
                Session.cookieHeaderWeb(),
                mapOf("Referer" to "$DOMAIN/", "Origin" to DOMAIN, "User-Agent" to UA_WEB)
            )
            val j = parseObj(resp)
            val cookies = collectCookieString(resp, j)
            val code = j.optInt("code", -1)
            Logger.log(
                "Login",
                "qrCheckWeb(weapi) code=$code setCookies=${resp.setCookies.size} musicU=${cookies.contains("MUSIC_U=")}"
            )
            if (code > 0) return QrPoll(j, cookies)
        } catch (e: Exception) {
            Logger.log("Login", "qrCheckWeb(weapi) 异常: ${e.message}")
        }
        // ② 兼容回退: 早期网页明文接口
        return try {
            val resp = Http.get(
                "$DOMAIN/api/login/qrcode/client/login?key=$key&type=1",
                Session.cookieHeaderWeb(),
                mapOf("User-Agent" to UA_WEB, "Referer" to "$DOMAIN/")
            )
            val j = parseObj(resp)
            val cookies = collectCookieString(resp, j)
            Logger.log("Login", "qrCheckWeb(plain) code=${j.optInt("code", -1)}")
            QrPoll(j, cookies)
        } catch (e: Exception) {
            Logger.log("Login", "qrCheckWeb(plain) 异常: ${e.message}")
            null
        }
    }

    fun sendCaptcha(ctx: Context, phone: String, ctcode: String = "86"): JSONObject {
        return callWeapi(ctx, "/api/sms/captcha/sent", JSONObject()
            .put("ctcode", ctcode)
            .put("secrete", "music_middleuser_pclogin")
            .put("cellphone", phone))
    }

    fun verifyCaptcha(ctx: Context, phone: String, captcha: String, ctcode: String = "86"): JSONObject {
        return callWeapi(ctx, "/api/sms/captcha/verify", JSONObject()
            .put("ctcode", ctcode)
            .put("cellphone", phone)
            .put("captcha", captcha))
    }

    fun loginByCaptcha(ctx: Context, phone: String, captcha: String, ctcode: String = "86"): JSONObject {
        ensureAnonymous(ctx)
        return callWeapi(ctx, "/api/login/cellphone", JSONObject()
            .put("phone", phone)
            .put("countrycode", ctcode)
            .put("captcha", captcha)
            .put("rememberLogin", "true"))
    }

    fun loginByCaptchaEapi(ctx: Context, phone: String, captcha: String, ctcode: String = "86"): JSONObject {
        ensureAnonymous(ctx)
        return callEapi(ctx, "/api/login/cellphone", JSONObject()
            .put("type", "1")
            .put("https", "true")
            .put("phone", phone)
            .put("countrycode", ctcode)
            .put("captcha", captcha)
            .put("remember", "true"))
    }

    fun loginByCaptchaOldWeapi(ctx: Context, phone: String, captcha: String, ctcode: String = "86"): JSONObject {
        ensureAnonymous(ctx)
        return callWeapi(ctx, "/api/login/cellphone", JSONObject()
            .put("phone", phone)
            .put("countrycode", ctcode)
            .put("captcha", captcha)
            .put("rememberLogin", "true"))
    }

    fun refreshLogin(ctx: Context): JSONObject {
        return callEapi(ctx, "/api/login/token/refresh", JSONObject())
    }

    fun accountInfo(ctx: Context): JSONObject {
        return callWeapi(ctx, "/api/w/nuser/account/get", JSONObject())
    }

    /** 账号检测结果 */
    data class AccountState(
        val valid: Boolean,
        val offline: Boolean,
        val uid: Long = 0,
        val nickname: String = "",
        val avatar: String = "",
        val message: String = ""
    )

    /**
     * 轻量校验登录态 (用于「Cookie 是否还有效」的检测 / 登录后校验)。
     *
     * - weapi 与 eapi 两条通道都试: 任意一条拿到真实 profile (uid>1) 即有效;
     * - 只有**两条通道都明确回答未登录** (code=200/301 且无 profile) 才判 INVALID;
     * - 其余情况 (网络异常 / 风控 -460 / 只失败了一条) 一律 offline=true,
     *   调用方**不要**清理登录态 —— 避免网络抖动把用户正常登录态误清。
     */
    fun accountState(ctx: Context): AccountState {
        var explicitNotLogged = 0
        var lastErr = ""
        val tries = listOf<() -> JSONObject>(
            { accountInfo(ctx) },
            { callEapi(ctx, "/api/w/nuser/account/get", JSONObject()) }
        )
        tries.forEachIndexed { idx, call ->
            try {
                val j = call()
                val code = j.optInt("code", -1)
                val profile = j.optJSONObject("profile")
                val uid = profile?.optLong("userId", 0L) ?: 0L
                Logger.log("LoginCheck", "accountState[$idx] code=$code profile=${profile != null} uid=$uid")
                if (profile != null && uid > 1L) {
                    return AccountState(
                        valid = true, offline = false, uid = uid,
                        nickname = profile.optString("nickname", ""),
                        avatar = profile.optString("avatarUrl", ""),
                        message = "登录有效"
                    )
                }
                if (code == 200 || code == 301) {
                    explicitNotLogged++
                    lastErr = "服务器返回未登录(code=$code)"
                } else {
                    lastErr = "code=$code"
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "网络异常"
                Logger.log("LoginCheck", "accountState[$idx] 异常: $lastErr")
            }
        }
        return if (explicitNotLogged >= 2) {
            AccountState(false, offline = false, message = "Cookie 已失效（服务器返回未登录）")
        } else {
            AccountState(false, offline = true, message = "无法确认登录状态：$lastErr")
        }
    }

    /** 登录后校验结果: 成功 / 明确无效 / 网络不可用(保留现场, 不要清登录态) */
    enum class LoginStatus { OK, INVALID, OFFLINE }

    /**
     * 扫码/Cookie 登录后: 拉取资料并严格校验登录态。
     *
     * ★ 修复: 旧实现校验失败时直接 Session.clearLogin(), 网络抖动一次就会把刚扫到的
     *   Cookie 和 WebView 里的网页登录态一起清掉 (表现为「扫了码却提示失败, 还得重扫」)。
     *   现在:
     *     - 网络不可用时自动重试 (最多 [retries] 次, 退避 0.7s / 1.4s);
     *     - 仍不可用返回 OFFLINE, 不清任何东西, 由调用方提示重试;
     *     - 只有服务端明确回答「未登录」才返回 INVALID, 由调用方决定回滚/清理。
     */
    fun afterLogin(ctx: Context, retries: Int = 3): LoginStatus {
        // 1) 尝试刷新登录态 (失败不影响后续校验)
        try {
            val refresh = refreshLogin(ctx)
            Logger.log("Login", "refreshLogin code=${refresh.optInt("code")}")
        } catch (e: Exception) {
            Logger.log("Login", "refreshLogin 异常: ${e.message}")
        }

        // 2) 双通道校验 + 瞬时网络失败重试
        for (attempt in 0 until retries.coerceAtLeast(1)) {
            val st = try {
                accountState(ctx)
            } catch (e: Exception) {
                AccountState(false, offline = true, message = e.message ?: "网络异常")
            }
            if (st.valid) {
                Session.nickname = st.nickname
                Session.avatar = st.avatar
                Session.uid = st.uid
                Session.lastSyncAuthFail = false
                Logger.log("Login", "登录成功: ${st.nickname} (uid=${st.uid})")
                return LoginStatus.OK
            }
            if (!st.offline) {
                Logger.log("Login", "校验失败(登录态无效): ${st.message}")
                return LoginStatus.INVALID
            }
            Logger.log("Login", "校验暂不可用(${attempt + 1}/$retries): ${st.message}")
            if (attempt < retries - 1) {
                try {
                    Thread.sleep(700L * (attempt + 1))
                } catch (_: InterruptedException) {
                }
            }
        }
        return LoginStatus.OFFLINE
    }

    // ================= 歌单 =================

    fun userPlaylists(ctx: Context, uid: Long, limit: Int = 100): List<Playlist> {
        if (uid <= 0) {
            Logger.log("API", "userPlaylists: uid=$uid <= 0, 返回空")
            return emptyList()
        }
        Logger.log("API", "userPlaylists: uid=$uid")
        val j = callWeapi(ctx, "/api/user/playlist", JSONObject()
            .put("uid", uid)
            .put("limit", limit)
            .put("offset", 0)
            .put("includeVideo", true))
        val arr = j.optJSONArray("playlist")
        Logger.log("API", "userPlaylists: code=${j.optInt("code")}, playlist=${arr?.length() ?: 0}个")
        if (arr == null) return emptyList()
        val list = ArrayList<Playlist>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val creatorUid = o.optJSONObject("creator")?.optLong("userId", 0) ?: 0L
            list.add(Playlist(
                id = o.optLong("id"),
                name = o.optString("name"),
                cover = o.optString("coverImgUrl"),
                trackCount = o.optInt("trackCount"),
                playCount = o.optLong("playCount"),
                isLiked = o.optString("name").contains("我喜欢的音乐") && creatorUid == uid
            ))
        }
        return list
    }

    // ================= 歌曲 =================

    fun playlistTracks(ctx: Context, id: Long, limit: Int = 1000): List<Song> {
        val detail = callEapi(ctx, "/api/v6/playlist/detail", JSONObject()
            .put("id", id).put("n", 100000).put("s", 8))
        val trackIds = detail.optJSONObject("playlist")?.optJSONArray("trackIds") ?: return emptyList()
        val ids = ArrayList<Long>()
        for (i in 0 until trackIds.length()) {
            val tid = trackIds.optJSONObject(i)?.optLong("id") ?: continue
            ids.add(tid)
            if (ids.size >= limit) break
        }
        return songDetails(ctx, ids)
    }

    fun songDetails(ctx: Context, ids: List<Long>): List<Song> {
        if (ids.isEmpty()) return emptyList()
        val result = ArrayList<Song>()
        ids.chunked(200).forEach { chunk ->
            val c = chunk.joinToString(",", prefix = "[", postfix = "]") { "{\"id\":$it}" }
            val j = callEapi(ctx, "/api/v3/song/detail", JSONObject().put("c", c))
            val arr = j.optJSONArray("songs") ?: return@forEach
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { result.add(parseSong(it)) }
            }
        }
        return result
    }

    private fun parseSong(o: JSONObject): Song {
        val ar = o.optJSONArray("ar") ?: o.optJSONArray("artists")
        val artists = if (ar == null) "" else
            (0 until ar.length()).mapNotNull { idx ->
                val obj = ar.optJSONObject(idx) ?: return@mapNotNull null
                obj.optString("name").ifEmpty { obj.optString("artistName") }.takeIf { it.isNotBlank() }
            }.joinToString(" / ")
        val al = o.optJSONObject("al") ?: o.optJSONObject("album")
        var dt = o.optLong("dt", 0)
        if (dt <= 0) dt = o.optLong("duration", 0)
        val tns = o.optJSONArray("tns")
        var alias = if (tns != null && tns.length() > 0) tns.optString(0, "") else ""
        var displayName = o.optString("name")
        if (alias.isNotBlank() && alias != displayName) {
            val nameIsCjk = containsCJK(displayName)
            val aliasIsCjk = containsCJK(alias)
            if (!nameIsCjk && aliasIsCjk) {
                val tmp = displayName
                displayName = alias
                alias = tmp
            }
        }
        return Song(
            id = if (o.optLong("id") > 0) o.optLong("id") else o.optLong("songId"),
            name = displayName.ifEmpty { o.optString("songName") },
            artists = artists,
            album = (al?.optString("name", "") ?: "").ifEmpty { o.optString("albumName") },
            duration = dt,
            cover = (al?.optString("picUrl", "") ?: "").ifEmpty { o.optString("picUrl") }
                .let { u -> if (u.startsWith("http://")) "https://" + u.removePrefix("http://") else u },
            fee = o.optInt("fee", 0),
            alias = alias
        )
    }

    private fun containsCJK(s: String): Boolean {
        if (s.isBlank()) return false
        for (c in s) {
            if (c in '\u4e00'..'\u9fff' || c in '\u3400'..'\u4dbf') return true
        }
        return false
    }

    fun search(ctx: Context, keyword: String, limit: Int = 30): List<Song> {
        if (keyword.isBlank()) return emptyList()
        val j = callWeapi(ctx, "/api/search/get", JSONObject()
            .put("s", keyword)
            .put("type", 1)
            .put("limit", limit)
            .put("offset", 0))
        val arr = j.optJSONObject("result")?.optJSONArray("songs") ?: return emptyList()
        val result = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { result.add(parseSong(it)) }
        }
        if (result.isNotEmpty()) {
            try {
                val details = songDetails(ctx, result.map { it.id })
                val map = details.associateBy { it.id }
                return result.map { s -> map[s.id] ?: s }
            } catch (_: Exception) {}
        }
        return result
    }

    fun searchUser(ctx: Context, keyword: String, limit: Int = 20): List<User> {
        if (keyword.isBlank()) return emptyList()
        val j = callWeapi(ctx, "/api/search/get", JSONObject()
            .put("s", keyword)
            .put("type", 1002)
            .put("limit", limit)
            .put("offset", 0))
        val arr = j.optJSONObject("result")?.optJSONArray("userprofiles") ?: return emptyList()
        val list = ArrayList<User>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(User(
                id = o.optLong("userId"),
                nickname = o.optString("nickname"),
                avatar = o.optString("avatarUrl"),
                signature = o.optString("signature", "")
            ))
        }
        return list
    }

    fun subscribePlaylist(ctx: Context, id: Long, subscribed: Boolean): JSONObject {
        val action = if (subscribed) "subscribe" else "unsubscribe"
        return callWeapi(ctx, "/api/playlist/$action", JSONObject().put("id", id))
    }

    fun likeSong(ctx: Context, id: Long, like: Boolean): JSONObject {
        return callWeapi(ctx, "/api/radio/like", JSONObject()
            .put("alg", "itembased")
            .put("trackId", id)
            .put("like", like)
            .put("time", "3"))
    }

    fun addSongToPlaylist(ctx: Context, pid: Long, songIds: List<Long>): JSONObject {
        val tracks = songIds.joinToString(",", prefix = "[", postfix = "]")
        return callWeapi(ctx, "/api/playlist/manipulate/tracks", JSONObject()
            .put("op", "add")
            .put("pid", pid)
            .put("trackIds", tracks))
    }

    fun recommendAnime(ctx: Context, count: Int = 20): List<Song> {
        try {
            val j = callWeapi(ctx, "/api/playlist/list", JSONObject()
                .put("cat", "ACG")
                .put("order", "hot")
                .put("limit", 50)
                .put("offset", 0)
                .put("total", true))
            val arr = j.optJSONArray("playlists")
            if (arr != null && arr.length() > 0) {
                val idx = (Math.random() * arr.length()).toInt()
                val id = arr.optJSONObject(idx)?.optLong("id") ?: 0L
                if (id > 0) {
                    val songs = playlistTracks(ctx, id, 50)
                    if (songs.size >= 5) return songs.shuffled().take(count)
                }
            }
        } catch (_: Exception) {}
        return fallbackSearch(ctx)
    }

    suspend fun recommendPool(
        ctx: Context,
        target: Int = 120,
        perPlaylist: Int = 40,
        playlistCount: Int = 6
    ): List<Song> = kotlinx.coroutines.coroutineScope {
        val result = ArrayList<Song>()
        try {
            val offset = kotlin.random.Random.nextInt(0, 12) * 30
            val j = callWeapi(ctx, "/api/playlist/list", JSONObject()
                .put("cat", "ACG")
                .put("order", "hot")
                .put("limit", 40)
                .put("offset", offset)
                .put("total", true))
            val arr = j.optJSONArray("playlists")
            if (arr != null && arr.length() > 0) {
                val indices = (0 until arr.length()).shuffled().take(playlistCount)
                // 并发拉取多个歌单歌曲, 首屏耗时从「6 个请求串行相加」降到「最慢的一个请求」
                val deferred = indices.mapNotNull { idx ->
                    val id = arr.optJSONObject(idx)?.optLong("id") ?: 0L
                    if (id <= 0L) null else async(kotlinx.coroutines.Dispatchers.IO) {
                        try { playlistTracks(ctx, id, perPlaylist) } catch (t: Throwable) {
                            Logger.warn("Recommend", "拉取歌单 $id 歌曲失败: ${t.javaClass.simpleName}")
                            emptyList<Song>()
                        }
                    }
                }
                for (d in deferred) {
                    result.addAll(d.await())
                    if (result.size >= target * 2) break
                }
            }
        } catch (t: Throwable) {
            Logger.error("Recommend", "获取 ACG 热门歌单列表异常", t)
        }
        val dedup = result.distinctBy { it.id }.shuffled()
        if (dedup.size >= 10) {
            dedup.take(target.coerceAtLeast(10))
        } else {
            val fb = runCatching { fallbackSearch(ctx) }.getOrDefault(emptyList())
            (dedup + fb).distinctBy { it.id }.shuffled().take(target.coerceAtLeast(10))
        }
    }

    private fun fallbackSearch(ctx: Context): List<Song> {
        val pool = listOf(
            "初音未来", "孤独摇滚", "鬼灭之刃", "我推的孩子", "进击的巨人",
            "泽野弘之", "四月是你的谎言", "紫罗兰永恒花园", "未闻花名", "你的名字",
            "间谍过家家", "咒术回战", "海贼王", "数码宝贝", "灌篮高手", "东方project"
        )
        val kw = pool[(Math.random() * pool.size).toInt()]
        return try { search(ctx, kw, 20).take(10) } catch (_: Exception) { emptyList() }
    }

    /**
     * 单次音源请求。
     *
     * ★ 关键: 返回值里带上服务器**实际**给的 level / br / size。
     *   level 参数是「上限」而不是「保证」, 例如请求 hires 但该曲只有 exhigh 时,
     *   服务器会返回 exhigh 的地址 —— 我们把它如实记录下来, 就能告诉用户
     *   「你选了 Hi-Res, 但这首歌只有 320k」, 而不是假装设置生效了。
     */
    fun songUrlInfo(ctx: Context, id: Long, level: String): PlayUrlInfo? {
        // 无损档位必须用 flac 编码, 否则会拿到打着 lossless 标签的 AAC
        val encode = if (level == "lossless" || level == "hires") "flac" else "aac"
        val j = callEapi(ctx, "/api/song/enhance/player/url/v1", JSONObject()
            .put("ids", "[$id]")
            .put("level", level)
            .put("encodeType", encode))
        val arr = j.optJSONArray("data") ?: return null
        val d = arr.optJSONObject(0) ?: return null
        val url = d.optString("url", "")
        if (url.isBlank()) return null
        return PlayUrlInfo(
            url = url,
            level = d.optString("level", ""),
            br = d.optInt("br", 0),
            size = d.optLong("size", 0L),
            source = "netease",
            requested = level
        )
    }

    /** 兼容旧调用: 只要 URL 字符串 */
    fun songUrl(ctx: Context, id: Long, level: String): String =
        songUrlInfo(ctx, id, level)?.url ?: ""

    /**
     * 按用户选择的音质解析音源。
     * 先按所选档位请求一次 (服务器会给出不高于该档位的最佳资源),
     * 失败(无版权/接口报错)时逐档降级重试。
     */
    fun resolvePlayUrl(ctx: Context, id: Long): PlayUrlInfo? {
        val order = listOf("hires", "lossless", "exhigh", "higher", "standard")
        val start = order.indexOf(Session.quality).coerceAtLeast(0)
        for (i in start until order.size) {
            try {
                val info = songUrlInfo(ctx, id, order[i])
                if (info != null) {
                    Logger.log(
                        "NeteaseApi",
                        "音源 id=$id 请求=${order[i]} 实际=${info.level} br=${info.br} size=${info.size}"
                    )
                    return info
                }
            } catch (e: Exception) {
                Logger.log("NeteaseApi", "音源 id=$id 档位=${order[i]} 失败: ${e.message}")
            }
        }
        return null
    }

    // ================= 歌词 / 收藏 =================

    fun lyric(ctx: Context, id: Long): JSONObject {
        val url = DOMAIN + "/api/song/lyric?id=$id&lv=-1&kv=-1&tv=-1"
        val resp = Http.get(url, Session.cookieHeader(), mapOf(
            "Referer" to DOMAIN,
            "User-Agent" to UA_WEAPI
        ))
        return parseObj(resp)
    }

    fun likelist(ctx: Context, uid: Long): Set<Long> {
        if (uid <= 0) return emptySet()
        try {
            val j = callEapi(ctx, "/api/song/like/get", JSONObject().put("uid", uid))
            val arr = j.optJSONArray("ids") ?: return emptySet()
            val set = HashSet<Long>()
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i, 0)
                if (id > 0) set.add(id)
            }
            return set
        } catch (_: Exception) {
            return emptySet()
        }
    }

    // ================= VIP 信息 =================

    data class VipInfo(
        val isVip: Boolean,
        val level: String,
        val expireTime: String
    )

    fun vipInfo(ctx: Context, uid: Long): VipInfo {
        try {
            val j = callEapi(ctx, "/api/music-vip-membership/client/vip/info", JSONObject().put("userId", uid))
            if (j.optInt("code", -1) == 200) {
                val d = j.optJSONObject("data") ?: return VipInfo(false, "", "")
                val level = d.optInt("redVipLevel", 0)
                val pkg = d.optJSONObject("musicPackage")
                var expire = pkg?.optLong("expireTime", 0) ?: 0L
                if (expire <= 0) expire = d.optLong("expireTime", d.optLong("redVipExpireTime", 0))
                val annual = d.optInt("redVipAnnualCount", 0)
                return VipInfo(
                    isVip = level > 0,
                    level = if (level > 0) "Lv.$level" else "",
                    expireTime = if (expire > 0) formatTime(expire)
                                 else if (annual > 0) "年费 · 累计 $annual 年" else ""
                )
            }
        } catch (_: Exception) {}
        try {
            val j = callEapi(ctx, "/api/music-vip-membership/front/vip/info", JSONObject().put("userId", uid))
            if (j.optInt("code", -1) == 200) {
                val d = j.optJSONObject("data") ?: return VipInfo(false, "", "")
                val level = d.optString("redVipLevel", "0")
                val lvl = level.toIntOrNull() ?: 0
                val annual = d.optInt("redVipAnnualCount", 0)
                return VipInfo(
                    isVip = lvl > 0,
                    level = if (lvl > 0) "Lv.$lvl" else "",
                    expireTime = if (annual > 0) "年费 · 累计 $annual 年" else ""
                )
            }
        } catch (_: Exception) {}
        return VipInfo(false, "", "")
    }

    // ================= 排行榜 / 听歌排行 =================

    /**
     * 网易云官方排行榜 (飙升/新歌/热歌/原创…)。
     * weapi /api/toplist, 返回的 list 元素结构与歌单一致, 可直接进 PlaylistActivity。
     */
    fun topLists(ctx: Context, limit: Int = 60): List<Playlist> {
        val j = callWeapi(ctx, "/api/toplist", JSONObject()
            .put("limit", limit)
            .put("offset", 0))
        val arr = j.optJSONArray("list") ?: return emptyList()
        Logger.log("API", "topLists: code=${j.optInt("code")}, 榜单=${arr.length()}个")
        val list = ArrayList<Playlist>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id")
            if (id <= 0) continue
            list.add(Playlist(
                id = id,
                name = o.optString("name"),
                cover = o.optString("coverImgUrl"),
                trackCount = o.optInt("trackCount"),
                playCount = o.optLong("playCount")
            ))
        }
        return list
    }

    /**
     * 读取「近一周听歌排行」(网易云 /api/v1/play/record, type=1)。
     * 登录后用于「我的」页展示: 近一周听歌次数 / 听过几首 / 最爱曲目。
     * ★ 与上报 (scrobble) 形成闭环: 播完一首歌 → weblog 上报 → 这里次数上涨。
     */
    data class RecordEntry(val song: Song, val playCount: Int)

    /** 用户听歌排行: type=1 最近一周 (weekData), type=0 所有时间 (allData)。失败返回 null 以便区分「真的没听过」和「接口报错」。 */
    fun userRecordEntries(ctx: Context, type: Int, limit: Int = 100): List<RecordEntry>? {
        val uid = Session.uid
        if (uid <= 0) return null
        val j = callWeapi(ctx, "/api/v1/play/record", JSONObject()
            .put("uid", uid).put("type", type))
        if (j.optInt("code", -1) != 200) return null
        val arr = (if (type == 1) j.optJSONArray("weekData") else j.optJSONArray("allData"))
            ?: j.optJSONArray(if (type == 1) "allData" else "weekData") ?: return emptyList()
        val out = ArrayList<RecordEntry>()
        for (i in 0 until minOf(arr.length(), limit)) {
            val o = arr.optJSONObject(i) ?: continue
            val so = o.optJSONObject("song") ?: continue
            val song = parseSong(so)
            if (song.id > 0) out.add(RecordEntry(song, o.optInt("playCount", 0)))
        }
        return out
    }

    fun weekRecord(ctx: Context): PlayRecordSummary {
        val entries = userRecordEntries(ctx, type = 1, limit = 200)
        if (entries != null) {
            val totalPlays = entries.sumOf { it.playCount }
            return PlayRecordSummary(totalPlays, entries.size, entries.take(5).map { it.song })
        }
        return PlayRecordSummary(0, 0, emptyList())
    }

    // ================= 听歌足迹 / 云端听歌记录 / 听歌时长读取 =================

    /** 云端听歌足迹聚合 (全部单位统一为秒) */
    data class ListenFootprint(
        val totalSec: Long?,          // 云端累计收听时长 (秒), null=接口不可用/需VIP
        val weekSec: Long?,           // 本周收听时长 (秒)
        val monthSec: Long?,          // 本月收听时长 (秒)
        val weekListenDays: Int?,     // 本周听歌天数
        val weekSongsToday: Int?,     // 今日云端已听歌曲数
        val weekPlayCount: Int,       // 本周歌单排行播放次数合计
        val achievement: String,      // 周报告成就文案 (可为空)
        val dailyMinutes: List<Pair<String, Long>>, // 近几天 (日期标签, 分钟) 收听时长
        val sourceLabel: String       // 数据来源说明 (官方直连 / 自建反代)
    )

    data class RecentCloudItem(val song: Song, val playedAtMs: Long)

    /** weapi 优先, 业务码非 200 时 eapi 兜底 */
    private fun callListenDual(ctx: Context, uri: String, data: JSONObject): JSONObject? {
        try {
            val w = callWeapi(ctx, uri, data)
            if (w.optInt("code", -1) == 200) return w
        } catch (t: Throwable) {
            Logger.warn("ListenData", "$uri weapi 异常: ${t.javaClass.simpleName}")
        }
        return try {
            val e = callEapi(ctx, uri, data)
            if (e.optInt("code", -1) == 200) e else null
        } catch (t: Throwable) {
            Logger.warn("ListenData", "$uri eapi 异常: ${t.javaClass.simpleName}")
            null
        }
    }

    /** 通过用户自建 NeteaseCloudMusicApi 反代读取 (仅用户主动配置了才走) */
    private fun proxyGet(ctx: Context, route: String, params: Map<String, String> = emptyMap()): JSONObject? {
        val base = Session.ncmProxyUrl.trim().trimEnd('/')
        if (base.isEmpty()) return null
        val qs = params.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        val url = base + route + (if (qs.isEmpty()) "" else "?$qs") +
            (if (qs.isEmpty()) "?" else "&") + "timestamp=${System.currentTimeMillis()}"
        val cookie = Session.cookieHeaderWeb()
        return try {
            val resp = Http.get(url, cookie, mapOf("User-Agent" to UA_WEB, "Referer" to "$DOMAIN/"))
            val j = parseObj(resp)
            if (j.optInt("code", -1) == 200) j else {
                Logger.warn("ListenData", "反代 $route 返回 code=${j.optInt("code")}")
                null
            }
        } catch (t: Throwable) {
            Logger.warn("ListenData", "反代 $route 失败: ${t.javaClass.simpleName}，将回退官方接口")
            null
        }
    }

    private fun proxyHostLabel(): String {
        val b = Session.ncmProxyUrl.trim()
        return if (b.isEmpty()) "官方接口直连" else "自建反代: " + b.removePrefix("https://").removePrefix("http://").take(36)
    }

    /**
     * 读取「我的」页听歌足迹: 累计时长 + 本周/本月时长 + 近几天分布 + 今日已听首数。
     * 单位核对: totalDuration=秒; realtime/report 的 playDuration 与 duration.duration=分钟。
     */
    suspend fun fetchListenFootprint(ctx: Context): ListenFootprint = kotlinx.coroutines.coroutineScope {
        val useProxy = Session.ncmProxyUrl.isNotBlank()
        var proxyFallback = java.util.concurrent.atomic.AtomicBoolean(false)

        fun <T> viaProxyOrOfficial(proxyBlock: () -> T?, officialBlock: () -> T?): T? {
            if (useProxy) {
                val p = runCatching { proxyBlock() }.getOrNull()
                if (p != null) return p
                proxyFallback.set(true)
            }
            return runCatching { officialBlock() }.getOrNull()
        }

        // 五个独立子请求并发拉取, 避免串行等待导致「我的」页空白数秒
        val totalDef = async(kotlinx.coroutines.Dispatchers.IO) {
            viaProxyOrOfficial(
                { proxyGet(ctx, "/listen/data/total") },
                { callListenDual(ctx, "/api/content/activity/listen/data/total", JSONObject()) }
            )
        }
        val weekDef = async(kotlinx.coroutines.Dispatchers.IO) {
            viaProxyOrOfficial(
                { proxyGet(ctx, "/listen/data/realtime/report", mapOf("type" to "week")) },
                { callListenDual(ctx, "/api/content/activity/listen/data/realtime/report", JSONObject().put("type", "week")) }
            )
        }
        val monthDef = async(kotlinx.coroutines.Dispatchers.IO) {
            viaProxyOrOfficial(
                { proxyGet(ctx, "/listen/data/realtime/report", mapOf("type" to "month")) },
                { callListenDual(ctx, "/api/content/activity/listen/data/realtime/report", JSONObject().put("type", "month")) }
            )
        }
        val todayDef = async(kotlinx.coroutines.Dispatchers.IO) {
            todayListenSongs(ctx, useProxy)
        }
        val weekRecDef = async(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { userRecordEntries(ctx, type = 1, limit = 200) }.getOrNull()
        }

        var totalSec: Long? = null
        totalDef.await()?.optJSONObject("data")?.let { d ->
            if (!d.isNull("totalDuration") && d.optDouble("totalDuration", -1.0) >= 0) {
                totalSec = d.optDouble("totalDuration").toLong() // 秒
            }
        }

        var weekSec: Long? = null
        var monthSec: Long? = null
        var weekDays: Int? = null
        var achievement = ""
        var daily = emptyList<Pair<String, Long>>()

        fun parseReport(j: JSONObject?, isWeek: Boolean) {
            val d = j?.optJSONObject("data") ?: return
            val block = d.optJSONObject("listenTimeDistributionBlock")
            if (block != null) {
                val mins = block.optDouble("playDuration", -1.0)
                if (mins >= 0) {
                    if (isWeek) weekSec = (mins * 60.0).toLong() else monthSec = (mins * 60.0).toLong()
                }
                if (isWeek && !block.isNull("listenDays")) weekDays = block.optInt("listenDays")
                val arr = block.optJSONArray("durationDetails")
                if (isWeek && arr != null) {
                    val list = ArrayList<Pair<String, Long>>()
                    for (i in 0 until minOf(arr.length(), 7)) {
                        val it = arr.optJSONObject(i) ?: continue
                        val period = it.optString("period").takeLast(5).replace('-', '/')
                        list.add(period to (it.optDouble("duration", 0.0).toLong()))
                    }
                    daily = list
                }
                if (isWeek) {
                    val at = block.optJSONObject("achievementTitle")
                    achievement = (at?.optString("mainTitle").orEmpty() + " " + at?.optString("subTitle").orEmpty()).trim()
                }
            }
        }

        parseReport(weekDef.await(), true)
        parseReport(monthDef.await(), false)

        val todaySongs = todayDef.await()
        val todayCount: Int? = todaySongs?.size
        val weekEntries = weekRecDef.await()
        val weekPlays = weekEntries?.sumOf { it.playCount } ?: 0

        val sourceLabel = when {
            !useProxy -> "官方接口直连"
            proxyFallback.get() -> proxyHostLabel() + "（部分接口回退官方直连）"
            else -> proxyHostLabel()
        }
        Logger.log("ListenData", "听歌足迹拉取: totalSec=$totalSec, weekSec=$weekSec, today=$todayCount, source=$sourceLabel")

        ListenFootprint(
            totalSec = totalSec,
            weekSec = weekSec,
            monthSec = monthSec,
            weekListenDays = weekDays,
            weekSongsToday = todayCount,
            weekPlayCount = weekPlays,
            achievement = achievement,
            dailyMinutes = daily,
            sourceLabel = sourceLabel
        )
    }

    /** 今日云端听过的歌曲 (用于统计今日首数; 失败返回 null) */
    fun todayListenSongs(ctx: Context, useProxy: Boolean = Session.ncmProxyUrl.isNotBlank()): List<Song>? {
        val j = if (useProxy) {
            proxyGet(ctx, "/listen/data/today/song/play/rank")
                ?: callListenDual(ctx, "/api/content/activity/listen/data/today/song/play/rank", JSONObject())
        } else {
            callListenDual(ctx, "/api/content/activity/listen/data/today/song/play/rank", JSONObject())
        } ?: return null
        val arr = j.optJSONObject("data")?.optJSONArray("songDTOs") ?: return null
        val out = ArrayList<Song>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val s = parseSong(o)
            if (s.id > 0) out.add(s)
        }
        return out
    }

    /**
     * 网易云云端「最近播放」列表 (/api/play-record/song/list, 最多最近 100 首)。
     * 响应: data.list[] = { resourceId, playTime (毫秒), data: <song> }。
     */
    fun recentCloudRecords(ctx: Context, limit: Int = 100): List<RecentCloudItem>? {
        val useProxy = Session.ncmProxyUrl.isNotBlank()
        val j = if (useProxy) {
            proxyGet(ctx, "/record/recent/song", mapOf("limit" to limit.toString()))
                ?: callListenDual(ctx, "/api/play-record/song/list", JSONObject().put("limit", limit))
        } else {
            callListenDual(ctx, "/api/play-record/song/list", JSONObject().put("limit", limit))
        } ?: return null
        val arr = j.optJSONObject("data")?.optJSONArray("list") ?: return null
        val out = ArrayList<RecentCloudItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val so = o.optJSONObject("data") ?: continue
            val s = parseSong(so)
            var ts = o.optLong("playTime", 0L)
            if (ts in 1 until 100_000_000_000L) ts *= 1000L // 秒时间戳兜底转毫秒
            if (s.id > 0) out.add(RecentCloudItem(s, ts))
        }
        return out
    }

    // ================= 播放记录上报 (听歌时长同步) =================

    /**
     * eapi 通道 (os=osx 网页播放器身份): 听歌记录上报专用。
     * 与 [callEapi] 唯一区别是 cookie 里的 os 强制为 osx, 让服务端按网页口径统计。
     */
    private fun callEapiWeb(ctx: Context, uri: String, data: JSONObject, host: String = "https://clientlog.music.163.com"): JSONObject {
        val payload = JSONObject(data.toString())
        val header = buildEapiHeader(ctx)
        // ★ 网页播放器身份 (os=osx): header、cookie、User-Agent 三者必须完全一致, 否则服务端忽略上报
        header.put("os", "osx")
        header.put("osver", "10.15.7")
        header.put("appver", "10.9.53")
        header.put("versioncode", "202605")
        header.put("mobilename", "")
        header.put("resolution", "1920x1080")
        header.remove("MUSIC_A")
        Session.cookieValue("NMTID").takeIf { it.isNotEmpty() }?.let { header.put("NMTID", it) }
        payload.put("header", header)
        payload.put("e_r", false)
        val params = NeteaseCrypto.eapi(uri, payload.toString())

        // Cookie: 完整登录态 cookie (保留 MUSIC_U/__csrf/NMTID 等) 合并 header 字段, 并统一 os=osx / appver
        val map = LinkedHashMap<String, String>()
        for (part in Session.cookieHeaderWeb().split(';')) {
            val t = part.trim()
            val eq = t.indexOf('=')
            if (eq > 0) map[t.substring(0, eq)] = t.substring(eq + 1)
        }
        val it = header.keys()
        while (it.hasNext()) {
            val k = it.next()
            map[k] = header.getString(k)
        }
        map["os"] = "osx"
        map["appver"] = "10.9.53"
        val cookieStr = map.entries.joinToString("; ") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        val macUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        val resp = Http.postForm(
            "$host/eapi/" + uri.removePrefix("/api/"),
            mapOf("params" to params),
            cookieStr,
            mapOf("User-Agent" to macUa, "Referer" to "$DOMAIN/", "Origin" to DOMAIN)
        )
        return parseObj(resp)
    }

    /**
     * 播放开始上报 (startplay): 歌曲进入网易云「最近播放」。
     * ★ 必须与 [scrobblePlay] 成对上报, 官方网页播放器就是两条日志。
     */
    fun scrobbleStart(ctx: Context, songId: Long, sourceId: Long): Boolean {
        if (!Session.isLoggedIn()) {
            Logger.log("Scrobble", "未登录, 跳过 startplay 上报")
            return false
        }
        if (!Session.syncPlayRecord) return false
        if (songId <= 0) return false
        val src = if (sourceId > 0) sourceId else 0L
        val logs = JSONArray().put(
            JSONObject().put("action", "startplay").put("json", JSONObject()
                .put("id", songId)
                .put("type", "song")
                .put("mainsite", "1")
                .put("mainsiteWeb", "1")
                .put("content", "id=$src"))
        ).toString()
        return postWeblog(ctx, logs, songId, "startplay")
    }

    /**
     * 播放结算上报 (play): 涨「听歌排行」次数 + 累计「听歌时长」。
     *
     * ★ 与官方网页播放器完全对齐 (2026 最新版 NeteaseCloudMusicApi scrobble):
     *   - end=playend / mainsite=1 / mainsiteWeb=1 / content=id=<sourceId>
     *   - cookie 必须 os=osx (网页口径), 否则服务端不计入听歌排行/时长
     *   - eapi 通道优先, weapi 兜底
     */
    fun scrobblePlay(ctx: Context, songId: Long, sourceId: Long, timeSec: Int): Boolean {
        if (!Session.isLoggedIn()) {
            Logger.log("Scrobble", "未登录, 跳过上报")
            return false
        }
        if (!Session.syncPlayRecord) {
            Logger.log("Scrobble", "设置中已关闭听歌记录同步, 跳过")
            return false
        }
        if (songId <= 0 || timeSec <= 0) return false
        val src = if (sourceId > 0) sourceId else 0L
        val logs = JSONArray().put(
            JSONObject().put("action", "play").put("json", JSONObject()
                .put("download", 0)
                .put("end", "playend")
                .put("id", songId)
                .put("sourceId", src)
                .put("time", timeSec)
                .put("type", "song")
                .put("wifi", 0)
                .put("source", "list")
                .put("mainsite", "1")
                .put("mainsiteWeb", "1")
                .put("content", "id=$src"))
        ).toString()
        return postWeblog(ctx, logs, songId, "play")
    }

    /** weblog 双通道发送 (eapi 优先, weapi 兜底), 均带 os=osx 网页身份 */
    private fun postWeblog(ctx: Context, logs: String, songId: Long, tag: String): Boolean {
        var code = -1
        for (host in listOf("https://clientlog.music.163.com", "https://interface.music.163.com", "https://interfacepc.music.163.com")) {
            try {
                code = callEapiWeb(ctx, "/api/feedback/weblog", JSONObject().put("logs", logs), host)
                    .optInt("code", -1)
                Logger.log("Scrobble", "weblog[$tag](eapi $host) code=$code songId=$songId")
                if (code == 200) {
                    Session.lastSyncAuthFail = false
                    return true
                }
                if (code == 301) {
                    Logger.log("Scrobble", "weblog[$tag] 返回 301: 登录态失效")
                    Session.lastSyncAuthFail = true
                    return false
                }
            } catch (e: Exception) {
                Logger.warn("Scrobble", "weblog[$tag](eapi $host) 异常: ${e.message}")
            }
        }
        try {
            val payload = JSONObject().put("logs", logs)
            Session.get("__csrf")?.takeIf { it.isNotEmpty() }?.let { payload.put("csrf_token", it) }
            val (params, encSecKey) = NeteaseCrypto.weapi(payload.toString())
            val resp = Http.postForm(
                DOMAIN + "/weapi/feedback/weblog",
                mapOf("params" to params, "encSecKey" to encSecKey),
                Session.cookieHeaderWeb(), // ★ os=osx 网页身份
                mapOf("Referer" to "$DOMAIN/", "Origin" to DOMAIN, "User-Agent" to UA_WEB)
            )
            code = parseObj(resp).optInt("code", -1)
            Logger.log("Scrobble", "weblog[$tag](weapi) code=$code songId=$songId")
            if (code == 200) {
                Session.lastSyncAuthFail = false
                return true
            }
            if (code == 301) Session.lastSyncAuthFail = true
        } catch (e: Exception) {
            Logger.log("Scrobble", "weblog[$tag](weapi) 异常: ${e.message}")
        }
        return false
    }

    // ================= NCBL 客户端日志上报 (听歌时长: PLV 播放记录 / PLD 时长) =================

    private const val NCBL_DOMAIN = "https://clientlog3.music.163.com"
    private const val NCBL_APP_VERSION = "3.1.35"      // 桌面客户端版本号
    private const val NCBL_APP_VERSION_CODE = "205293"
    private const val NCBL_OSVER = "Microsoft-Windows-10-Professional-build-19045-64bit"
    private val ncblSeqCounter = java.util.concurrent.atomic.AtomicInteger(1)

    /** cookie 摘要 (meta): 随 payload 一起加密上传 */
    private fun ncblMeta(): JSONObject {
        val meta = JSONObject()
        meta.put("JSESSIONID-WYYY", "")
        meta.put("MUSIC_U", Session.cookieValue("MUSIC_U"))
        meta.put("NMTID", Session.cookieValue("NMTID"))
        meta.put("WEVNSM", Session.cookieValue("WEVNSM").ifEmpty { "1.0.0" })
        meta.put("WNMCID", Session.cookieValue("WNMCID"))
        meta.put("__csrf", Session.cookieValue("__csrf"))
        meta.put("_iuqxldmzr_", "33")
        meta.put("_ntes_nnid", ",")
        meta.put("_ntes_nuid", Session.cookieValue("_ntes_nuid"))
        meta.put("appver", "$NCBL_APP_VERSION.$NCBL_APP_VERSION_CODE")
        meta.put("channel", Session.cookieValue("channel").ifEmpty { "netease" })
        meta.put("clientSign", "")
        meta.put("deviceId", Session.cookieValue("deviceId").ifEmpty { Session.get("deviceId").orEmpty() })
        meta.put("mode", "")
        meta.put("ntes_kaola_ad", "1")
        meta.put("os", "pc")
        meta.put("osver", NCBL_OSVER)
        return meta
    }

    /** 上传请求头 cookie (桌面客户端口径) */
    private fun ncblCookie(): String = arrayOf(
        "JSESSIONID-WYYY=",
        "MUSIC_U=${Session.cookieValue("MUSIC_U")}",
        "NMTID=${Session.cookieValue("NMTID")}",
        "WEVNSM=${Session.cookieValue("WEVNSM").ifEmpty { "1.0.0" }}",
        "WNMCID=${Session.cookieValue("WNMCID")}",
        "__csrf=${Session.cookieValue("__csrf")}",
        "__remember_me=true",
        "_iuqxldmzr_=33",
        "_ntes_nnid=,",
        "_ntes_nuid=${Session.cookieValue("_ntes_nuid")}",
        "appver=$NCBL_APP_VERSION.$NCBL_APP_VERSION_CODE",
        "channel=${Session.cookieValue("channel").ifEmpty { "netease" }}",
        "clientSign=",
        "deviceId=${Session.cookieValue("deviceId").ifEmpty { "pc_" + (Session.cookieValue("MUSIC_U").hashCode().toLong() and 0xFFFFFFFFL).toString(16) }}",
        "mode=",
        "ntes_kaola_ad=1",
        "os=pc",
        "osver=$NCBL_OSVER"
    ).joinToString("; ")

    private fun srcId(sourceId: Long, songId: Long): String =
        if (sourceId > 0) sourceId.toString() else songId.toString()

    /** 组装 multipart 并上传一条 NCBL 记录 */
    private fun ncblUpload(action: String, recordJson: JSONObject): Boolean {
        if (!Session.isLoggedIn()) {
            Logger.log("Ncbl", "未登录, 跳过 $action 上报")
            return false
        }
        return try {
            val ts = System.currentTimeMillis() / 1000
            val bodyStr = "$ts\u0001$action\u0001" + recordJson.toString()
            val payload = Ncbl.encrypt(
                ncblMeta().toString().toByteArray(Charsets.UTF_8),
                bodyStr.toByteArray(Charsets.UTF_8)
            )
            val boundary = Ncbl.randomHex32()
            val seq = ncblSeqCounter.getAndIncrement() % 1000000000
            val fileName = "op_${10000 + (Math.random() * 90000).toInt()}_${seq}_" +
                (1 + (Math.random() * 4294967295.0).toLong())
            val CRLF = "\r\n"
            // ★ 必须恰好 2 个 CRLF (一个空行): 之前写成 3 个 CRLF 导致 NCBL 二进制前面多出 \r\n,
            //   服务端按魔数校验失败而静默丢弃, 但 HTTP 接口依然返回 code=200! 这就是听歌时长一直不涨的直接根因。
            val head = (
                "--$boundary$CRLF" +
                    "Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"$CRLF" +
                    "Content-Type: multipart/form-data$CRLF$CRLF"
                ).toByteArray(Charsets.UTF_8)
            val foot = ("$CRLF--$boundary--$CRLF").toByteArray(Charsets.UTF_8)
            val multipart = head + payload + foot
            val resp = Http.postRaw(
                "$NCBL_DOMAIN/api/clientlog/encrypt/upload?multiupload=true",
                multipart,
                "multipart/form-data; boundary=$boundary",
                ncblCookie(),
                mapOf(
                    "Referer" to "https://music.163.com/di",
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Safari/537.36 Chrome/91.0.4472.164 " +
                        "NeteaseMusicDesktop/$NCBL_APP_VERSION"
                )
            )
            val j = JSONObject(resp.body)
            val successFiles = j.optJSONObject("data")?.optJSONArray("successfiles")
            val ok = j.optInt("code", -1) == 200 &&
                (successFiles?.toString()?.contains(fileName) == true)
            Logger.log("Ncbl", "$action 上传: code=${j.optInt("code")} ok=$ok resp=${resp.body.take(150)}")
            ok
        } catch (e: Exception) {
            Logger.log("Ncbl", "$action 上传异常: ${e.message}")
            false
        }
    }

    /**
     * PLV 上报: 播放开始 (进「最近播放」+ 播放记录)。
     * 与 [ncblUploadPld] 成对, 官方桌面客户端同款 NCBL 通道。
     */
    fun ncblUploadPlv(ctx: Context, songId: Long, sourceId: Long, durationSec: Long, bitrate: Int = 320, level: String = "exhigh"): Boolean {
        if (songId <= 0) return false
        val now = System.currentTimeMillis()
        val addRefer = "[F:63][${now}#933#$NCBL_APP_VERSION#$NCBL_APP_VERSION_CODE#c9156c3]" +
            "[e][2][23][cell_pc_songlist_song:2|page_pc_songlist_songflow|page_mine_like_music]" +
            "[$songId:song:x:x|:::|${srcId(sourceId, songId)}:list::]"
        val multiRefers = JSONArray()
            .put("[F:26][s][18][_ai]")
            .put("[F:26][s][12][_ai]")
            .put("[F:63][${now}#933#$NCBL_APP_VERSION#$NCBL_APP_VERSION_CODE#c9156c3]" +
                "[e][2][8][cell_pc_main_tab_entrance:6|page_pc_main_tab][我喜欢的音乐:spm::|:::]")
            .put("[F:26][s][5][_ai]")
            .put("[F:26][s][0][_ai]")
        val data = JSONObject()
        data.put("mode", "circulation")
        data.put("download", 0)
        data.put("alg", "")
        data.put("status", "front")
        data.put("id", songId.toString())
        data.put("bitrate", bitrate)
        data.put("type", "song")
        data.put("is_listentogether", 0)
        data.put("source", "list")
        data.put("is_heart", 0)
        data.put("resource_ratio", "")
        data.put("resource_time", durationSec.coerceAtLeast(1))
        data.put("musiceffect_id", "")
        data.put("app_mode", 2)
        data.put("bitrate_level", level)
        data.put("_addrefer", addRefer)
        data.put("_multirefers", multiRefers)
        data.put("vipType", Session.cookieValue("vipType").toIntOrNull() ?: 0)
        data.put("fee", 1)
        data.put("file", 4)
        data.put("rightSource", 0)
        data.put("sourceId", srcId(sourceId, songId))
        data.put("sourcetype", "track")
        data.put("libra_abt", "")
        data.put("channel", Session.cookieValue("channel").ifEmpty { "netease" })
        data.put("curStartChannel", "")
        return ncblUpload("_plv", data)
    }

    /**
     * PLD 上报: 播放时长结算 (涨「听歌时长」)。
     * ★ 这是网易云客户端「听歌时长」的正式上报通道 (NCBL 加密日志)。
     */
    fun ncblUploadPld(ctx: Context, songId: Long, sourceId: Long, timeSec: Int, durationSec: Long, bitrate: Int = 320, level: String = "exhigh"): Boolean {
        if (songId <= 0 || timeSec <= 0) return false
        val now = System.currentTimeMillis()
        val addRefer = "[F:63][${now}#616#$NCBL_APP_VERSION#$NCBL_APP_VERSION_CODE#c9156c3]" +
            "[e][2][92][btn_pc_cover_play|cell_pc_songlist_song:6|page_pc_songlist_songflow|page_mine_like_music]" +
            "[:::|$songId:song:x:x|:::|${srcId(sourceId, songId)}:list::]"
        val multiRefers = JSONArray()
            .put("[F:26][s][87][_ai]")
            .put("[F:26][s][81][_ai]")
            .put("[F:26][s][75][_ai]")
            .put("[F:26][s][69][_ai]")
            .put("[F:26][s][63][_ai]")
        val data = JSONObject()
        data.put("mode", "circulation")
        data.put("download", 0)
        data.put("alg", "")
        data.put("status", "front")
        data.put("id", songId.toString())
        data.put("time", timeSec)
        data.put("type", "song")
        data.put("is_listentogether", 0)
        data.put("source", "list")
        data.put("is_heart", 0)
        data.put("realtime", timeSec)
        data.put("resource_ratio", "")
        data.put("resource_time", durationSec.coerceAtLeast(1))
        data.put("musiceffect_id", "1001")
        data.put("app_mode", 1)
        data.put("lyriceffect", "default")
        data.put("displayMode", "classic")
        data.put("bitrate", 320)
        data.put("bitrate_level", level)
        data.put("_addrefer", addRefer)
        data.put("_multirefers", multiRefers)
        data.put("vipType", Session.cookieValue("vipType").toIntOrNull() ?: 0)
        data.put("fee", 8)
        data.put("file", 4)
        data.put("rightSource", 0)
        data.put("sourceId", srcId(sourceId, songId))
        data.put("sourcetype", "track")
        data.put("end", "interrupt") // 对齐上游桌面端 buildPld: 增量时长上报固定 interrupt
        data.put("libra_abt", "")
        data.put("channel", Session.cookieValue("channel").ifEmpty { "netease" })
        data.put("curStartChannel", "")
        return ncblUpload("_pld", data)
    }

    /**
     * 读取「听歌排行」中某首歌的累计播放次数。
     * 用于上报后自检: 次数上涨 = 网易云确实收到了这次播放 (听歌记录/听歌时长随之更新)。
     * @return 次数, -1 表示查询失败
     */
    fun playCount(ctx: Context, uid: Long, songId: Long): Int {
        if (uid <= 0 || songId <= 0) return -1
        return try {
            val j = callWeapi(ctx, "/api/v1/play/record", JSONObject()
                .put("uid", uid).put("type", 0))
            if (j.optInt("code", -1) != 200) return -1
            val arr = j.optJSONArray("allData") ?: return -1
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optJSONObject("song")?.optLong("id", 0) ?: o.optLong("songId", 0)
                if (id == songId) return o.optInt("playCount", 0)
            }
            0
        } catch (e: Exception) {
            Logger.log("Scrobble", "playCount 查询异常: ${e.message}")
            -1
        }
    }

    private fun formatTime(ms: Long): String {
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            sdf.format(java.util.Date(ms))
        } catch (_: Exception) {
            ms.toString()
        }
    }
}