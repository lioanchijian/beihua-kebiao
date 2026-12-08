package com.buct.course.toolbox.finance

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 一条学生收入（补贴 / 勤工 / 奖学金等）。 */
data class FinanceIncome(
    val year: String,
    val month: String,
    val serialNo: String,
    /** 发放项目名称，如「本伙食补贴」「本勤工」 */
    val item: String,
    /** 金额（元） */
    val amountYuan: Double,
    /** 税额（元） */
    val taxYuan: Double,
    /** 实发（元） */
    val actualYuan: Double,
    /** 录入日期 */
    val inputDate: String,
    /** 银行账号，已脱敏 */
    val bankAccount: String
)

/** 一条缴费记录。 */
data class FinanceCost(
    /** 缴费期间，如 2026 */
    val period: String,
    val itemCode: String,
    /** 收费项目，如「001/高校学费」 */
    val itemName: String,
    val shouldYuan: Double,
    val actualYuan: Double,
    val reduceYuan: Double,
    val oweYuan: Double
)

/** 学籍信息。 */
data class FinanceStudent(
    val name: String,
    val studentId: String,
    val gender: String,
    val college: String,
    val major: String,
    val clazz: String,
    val status: String,
    /** 银行账号，已脱敏 */
    val bankAccount: String
)

class FinanceAuthException(message: String) : IOException(message)

/**
 * 财务查询（cwcx）客户端。
 *
 * 登录链路（全部自动，无需 cwmh 账号密码、无需验证码）：
 *
 * ```
 * sidportal TGC
 *   → GET sidportal/login?service=https://cwmh.buct.edu.cn/dlpt/caslogin.aspx
 *   → 302 cwmh/dlpt/caslogin.aspx?ticket=ST-xxx
 *   → 302 /dlpt/Newindex.aspx，下发 ASP.NET_SessionId + yhbh
 *   → GET cwmh/dlpt/jump.aspx?sysid=yssb
 *   → 302 cwcx/gxzhcxzhb/login?Userid=...&iCypt=...&iStamp=...
 *   → POST cwcx/api-zhcx/login（username, password=iCypt, stamp=iStamp, yzm=yzm）
 *   → JWT token + Set-Cookie: JSESSIONID
 *   → 后续接口：Authorization: Bearer <token> + Cookie: JSESSIONID
 * ```
 *
 * 其中 `iCypt` 每次调用 jump.aspx 都会重新生成，因此不需要缓存任何固定令牌。
 */
object FinanceClient {

    private const val CWMH = "https://cwmh.buct.edu.cn"
    private const val CWCX = "https://cwcx.buct.edu.cn"
    private const val SID = "https://sidportal.buct.edu.cn"

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val FORM_MEDIA = "application/x-www-form-urlencoded".toMediaType()

    /** 只存 cwmh 会话相关 cookie（ASP.NET_SessionId / yhbh）。 */
    private val cookieJar = object : CookieJar {
        private val store = mutableListOf<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(store) {
            cookies.forEach { incoming ->
                store.removeAll {
                    it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path
                }
                if (incoming.expiresAt > System.currentTimeMillis()) store += incoming
            }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(store) {
            store.removeAll { it.expiresAt <= System.currentTimeMillis() }
            store.filter { it.matches(url) }.toList()
        }
        fun clear() = synchronized(store) { store.clear() }
        /** 按名字取 Cookie，不看域名：走 WebVPN 时业务 Cookie 会挂在 w.buct.edu.cn 名下。 */
        fun valueOf(name: String): String? = synchronized(store) {
            store.filter { it.name == name && it.expiresAt > System.currentTimeMillis() }
                .maxByOrNull { it.expiresAt }?.value
        }
    }

    /**
     * 不跟随重定向：jump.aspx 需要从 302 的 Location 里取 iCypt。
     * cwmh / cwcx 校外不可直连，与校园卡一样经 [BuctWebVpn] 走「直连优先 + 失败降级 WebVPN」。
     */
    private val client: OkHttpClient by lazy {
        com.buct.course.login.BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .dns(com.buct.course.login.BuctDns)
                .cookieJar(cookieJar)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build()
        )
    }

    private val sessionLock = Any()

    @Volatile private var cwcxToken = ""
    @Volatile private var cwcxJSessionId = ""
    @Volatile private var tokenExpireAtMs = 0L
    @Volatile private var lastFailure = ""
    @Volatile private var lastVpnProbeAtMs = 0L
    @Volatile private var lastLoginAttemptAtMs = 0L

    fun lastFailure(): String = lastFailure

    /** 校园网直连重试时清掉 8 秒节流，避免刚打开页面的一次失败把后续刷新也一起挡住。 */
    fun resetLoginThrottle() {
        lastLoginAttemptAtMs = 0L
    }

    /** 调试钩子：自动登录链路每一步的结果（学籍读取 / 跳转 / 登录），release 不接。 */
    @Volatile var onDebug: ((String) -> Unit)? = null

    private fun debug(message: String) {
        com.buct.course.util.DiagLog.i("Finance", message)
        onDebug?.invoke(message)
    }

    fun hasSession(): Boolean = System.currentTimeMillis() < tokenExpireAtMs

    /** 退出登录时由 [com.buct.course.portal.PortalSsoManager.clearAll] 调用。 */
    fun clearSession() = synchronized(sessionLock) {
        cookieJar.clear()
        cwcxToken = ""
        cwcxJSessionId = ""
        tokenExpireAtMs = 0L
    }

    /**
     * 用统一认证的 TGC 完成整条财务登录链。
     *
     * @param tgc sidportal 的 SOURCEID_TGC
     * @param sidCookies 可选的其它 sidportal cookie（rg_objectid、SESSION 等，拼成 "a=b; c=d"）
     */
    /**
     * @param fallbackUserId 走 WebVPN 时 cwmh 的 `yhbh` Cookie 由 VPN 网关托管、本地读不到，
     * 此时用它（学号）兜底；为空则保持原行为。
     */
    /** 用 sidportal 的整串 Cookie 登录财务，自动拆出 SOURCEID_TGC。 */
    fun loginWithCookieHeader(cookieHeader: String, fallbackUserId: String) {
        val (tgc, rest) = parseSidTgc(cookieHeader)
        login(tgc, rest, fallbackUserId)
    }

    fun login(tgc: String, sidCookies: String = "", fallbackUserId: String = "") {        if (tgc.isBlank()) throw FinanceAuthException("缺少统一认证会话，请先登录")
        if (com.buct.course.BuildConfig.DEBUG) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastVpnProbeAtMs > 30_000L) {
                lastVpnProbeAtMs = now
                // 探针会额外换票，先停用，避免和真实登录互相踢票。
                // runCatching { com.buct.course.login.BuctWebVpn.debugProbeFinanceEntry() }
            }
        }
        synchronized(sessionLock) {
            val attemptAt = android.os.SystemClock.elapsedRealtime()
            if (attemptAt - lastLoginAttemptAtMs < 8_000L) {
                throw FinanceAuthException("财务登录正在重试，请稍候")
            }
            lastLoginAttemptAtMs = attemptAt
            cookieJar.clear()
            cwcxToken = ""
            cwcxJSessionId = ""
            tokenExpireAtMs = 0L

            // 财务登录前换一张新网关票：旧票在多次失败后可能已被网关吊销。
            com.buct.course.login.BuctWebVpn.adoptZteCid(sidCookies)
            runCatching { com.buct.course.login.BuctWebVpn.ensureTicket(forceRefresh = false, forceFreshSid = false) }
                .onFailure { debug("财务1 换票异常：${it.javaClass.simpleName}") }
            // 刚做过一次统一认证登录，TGC 可能已轮换，不能再用调用方传进来的旧值。
            val activeSid = runCatching { com.buct.course.login.BuctWebVpn.sidCookies() }
                .getOrDefault("").ifBlank { sidCookies }
            val (activeTgc, activeRest) = parseSidTgc(activeSid)
            val activeCookieTgc = activeTgc.ifBlank { tgc }
            com.buct.course.login.BuctWebVpn.adoptZteCid(activeSid)
            // 财务的 CAS 登录页本身可直连；先清掉历史失败留下的“强制走 WebVPN”标记，
            // 让 cwmh 的 302 登录链按浏览器方式直连跑一遍，失败再自动降级。
            com.buct.course.login.BuctWebVpn.clearPreferVpn("cwmh.buct.edu.cn")
            com.buct.course.login.BuctWebVpn.clearPreferVpn("cwcx.buct.edu.cn")

            // 优先复刻浏览器从 WebVPN 门户点“我的财务”的导航链：
            // cwmh caslogin → portal CAS → sidportal（带 TGC 自动出票）→ cwmh。
            // 这条链能让 Wengine 在网关侧建立完整的 cwmh 会话；直接拿 ST 票反而只拿到半个会话。
            val portalLogged = runCatching {
                loginCwmhViaPortal(activeCookieTgc, activeRest)
            }
                .onFailure { debug("财务1 门户跳转异常：${it.javaClass.simpleName} ${it.message}") }
                .getOrDefault(false)
            if (portalLogged) {
                val portalUserId = fallbackUserId.trim()
                if (portalUserId.isBlank()) {
                    lastFailure = "cwmh-portal-no-yhbh"
                    throw FinanceAuthException("财务平台未返回用户编号")
                }
                debug("财务2 cwmh：门户跳转登录成功 userId=${if (portalUserId.isBlank()) "空" else "有"}")
                completeCwcx(portalUserId)
                return
            }

            // 门户跳转过程中 WebVPN 可能强制换票，统一认证 TGC 也随之轮换。
            // 必须重新读一次会话，否则 fallback CAS 会拿旧 TGC 换票并收到登录页（HTTP 200）。
            val settledSid = runCatching { com.buct.course.login.BuctWebVpn.sidCookies() }
                .getOrDefault("").ifBlank { activeSid }
            var (casTgc, casRest) = parseSidTgc(settledSid)
            if (casTgc.isBlank()) casTgc = activeCookieTgc

            fun requestCasTicket(tgc: String, rest: String): String {
                val casService = "$CWMH/dlpt/caslogin.aspx"
                val casUrl = "$SID/login?service=${URLEncoder.encode(casService, "UTF-8")}"
                val cookieHeader = sidCookieHeader(tgc, rest)
                return client.newCall(
                    Request.Builder()
                        .url(casUrl)
                        .header("User-Agent", com.buct.course.login.BuctWebVpn.SID_PORTAL_UA)
                        .header(
                            "Accept",
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                        )
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .header("Upgrade-Insecure-Requests", "1")
                        .header("Sec-Fetch-Dest", "document")
                        .header("Sec-Fetch-Mode", "navigate")
                        .header("Sec-Fetch-Site", "same-origin")
                        .header("Sec-Fetch-User", "?1")
                        .header("Referer", "$SID/login")
                        .header("Cookie", cookieHeader)
                        .get()
                        .build()
                ).execute().use { resp ->
                    val loc = resp.header("Location").orEmpty()
                    debug("财务1 CAS：HTTP ${resp.code} loc=${loc.take(220)}")
                    if (resp.code !in 300..399) {
                        throw FinanceAuthException("统一认证未通过（HTTP ${resp.code}）")
                    }
                    loc
                }
            }

            // 1) CAS：sidportal → cwmh/caslogin.aspx?ticket=ST
            debug("财务1 CAS：开始")
            val casTicket = runCatching {
                requestCasTicket(casTgc, casRest)
            }.getOrElse { first ->
                val staleSso = first is FinanceAuthException &&
                    first.message.orEmpty().contains("统一认证未通过")
                if (!staleSso) {
                    lastFailure = "cas-${first.javaClass.simpleName}"
                    throw first
                }
                // TGC 在门户跳转后失效/轮换：强制换一张新票并重读会话，再试最后一次。
                debug("财务1 CAS：票据失效，刷新统一认证后重试")
                runCatching {
                    com.buct.course.login.BuctWebVpn.ensureTicket(
                        forceRefresh = true,
                        forceFreshSid = true
                    )
                }
                val freshSid = runCatching { com.buct.course.login.BuctWebVpn.sidCookies() }
                    .getOrDefault("").ifBlank { settledSid }
                val (freshTgc, freshRest) = parseSidTgc(freshSid)
                if (freshTgc.isBlank() || freshTgc == casTgc) {
                    lastFailure = "cas-http200"
                    throw first
                }
                casTgc = freshTgc
                casRest = freshRest
                runCatching { requestCasTicket(casTgc, casRest) }.getOrElse {
                    lastFailure = "cas-${it.javaClass.simpleName}"
                    throw it
                }
            }
            if (casTicket.isBlank()) throw FinanceAuthException("未获取到财务平台登录票据")

            // 2) cwmh 校验 ticket，拿到 ASP.NET_SessionId + yhbh
            debug("财务1 CAS：拿到票据")
            val cwmhTicketUrl = if (casTicket.startsWith("http")) casTicket else "$CWMH$casTicket"
            var viaWebVpn = false
            var cwmhLocation = ""
            val hasSession = runCatching {
                client.newCall(
                    Request.Builder()
                        .url(cwmhTicketUrl)
                        .header("Cookie", cookieHeaderFor(cwmhTicketUrl))
                        .get()
                        .build()
                ).execute().use { resp ->
                    captureCookies(resp, cwmhTicketUrl)
                    viaWebVpn = resp.header(com.buct.course.login.BuctWebVpn.HEADER_VIA_WEBVPN) == "1"
                    cwmhLocation = resp.header("Location").orEmpty()
                    // 302 → /dlpt/Newindex.aspx 即成功；200 一般是登录页
                    resp.code in 300..399
                }
            }.getOrElse {
                lastFailure = "cwmh-${it.javaClass.simpleName}"
                debug("财务1 cwmh 异常：${it.javaClass.simpleName} ${it.message}")
                throw it
            }
            if (!hasSession) {
                lastFailure = "cwmh-cas-rejected"
                throw FinanceAuthException("财务平台拒绝了统一认证票据")
            }
            val userId = cookieJar.valueOf("yhbh")
                ?: fallbackUserId.trim().takeIf { viaWebVpn && it.isNotBlank() }
                .orEmpty()
            if (userId.isBlank()) {
                lastFailure = "cwmh-no-yhbh"
                throw FinanceAuthException("财务平台未返回用户编号")
            }

            debug("财务2 cwmh：通过 viaWebVpn=$viaWebVpn userId=${if (userId.isBlank()) "空" else "有"} loc=${cwmhLocation.take(300)}")
            // Wengine 把 cwmh 的 ASP.NET_SessionId / yhbh 存在网关侧，Set-Cookie 只回 refresh。
            // 必须从网关 Cookie API 取回，否则下一条 Newindex 又会被踢回登录页。
            if (viaWebVpn) {
                importGatewayCookies("cwmh.buct.edu.cn", "/dlpt/Newindex.aspx", "$CWMH/")
            }
            // 3) jump.aspx 生成一次性 iCypt
            completeCwcx(userId)
        }
    }

    /** cwmh 会话已建立后，统一完成 jump → cwcx 登录。 */
    private fun completeCwcx(userId: String) {
        val cypt = fetchCypt()
        if (cypt == null) {
            val jsid = cookieJar.valueOf("JSESSIONID").orEmpty()
            if (jsid.isBlank()) {
                lastFailure = "cwmh-jump-no-session"
                throw FinanceAuthException("财务平台未返回 cwcx 会话，请连接校园网后重试")
            }
            cwcxJSessionId = jsid
            cwcxToken = ""
            tokenExpireAtMs = System.currentTimeMillis() + 20 * 60 * 1000L
            lastFailure = ""
            debug("财务4 cwcx：cwmh 会话直通，jsid=有")
            return
        }
        val (iCypt, iStamp) = cypt

        // 4) cwcx 免密登录
        debug("财务3 jump：拿到 iCypt")
        loginCwcx(userId, iCypt, iStamp)
        // cwcx 的 _zte_cid_ 也在网关侧，补一次，避免后续接口被判未登录。
        importGatewayCookies("cwcx.buct.edu.cn", "/zl/tjtb", "$CWCX/")
        debug("财务4 cwcx：登录成功")
    }

    /**
     * 从 cwmh caslogin 开始，按浏览器导航顺序走完整条 CAS 链。
     * 只使用 GET，不提交任何表单；sidportal 那一步靠已有 TGC 自动出票。
     */
    private fun loginCwmhViaPortal(tgc: String, sidCookies: String): Boolean {
        val sidHeader = buildString {
            append("SOURCEID_TGC=").append(tgc)
            if (sidCookies.isNotBlank()) append("; ").append(sidCookies)
        }
        var next = "$CWMH/dlpt/caslogin.aspx"
        var referer = "$CWMH/"
        for (hop in 0 until 10) {
            val url = next.toHttpUrlOrNull() ?: return false
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", com.buct.course.login.BuctWebVpn.SID_PORTAL_UA)
                .header(
                    "Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                )
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "same-origin")
                .header("Sec-Fetch-User", "?1")
                .header("Referer", referer)
            val cookie = when {
                url.host.contains("sidportal", true) || url.host.contains("portal.buct", true) -> sidHeader
                // 浏览器里 cwmh 的 ASP.NET_SessionId/yhbh 只存在网关侧，本地 Cookie 头只有网关票。
                url.host.contains("cwmh", true) || url.host.contains("cwcx", true) -> ""
                else -> cookieHeaderFor(next)
            }
            if (cookie.isNotBlank()) builder.header("Cookie", cookie)
            val cookieNames = cookie.split(';').mapNotNull {
                val eq = it.indexOf('=')
                if (eq > 0) it.substring(0, eq).trim() else null
            }.joinToString(",")

            val resp = try {
                client.newCall(builder.get().build()).execute()
            } catch (e: IOException) {
                debug("财务1 门户跳转#$hop 异常：${e.javaClass.simpleName} ${e.message}")
                return false
            }
            resp.use {
                captureCookies(it, next)
                val code = it.code
                val loc = it.header("Location").orEmpty()
                val body = if (code == 200) runCatching { it.body?.string().orEmpty() }.getOrDefault("") else ""
                debug(
                    "财务1 门户跳转#$hop HTTP $code host=${url.host} ck=$cookieNames " +
                        "loc=${loc.take(220)} body=${body.replace("\\s+".toRegex(), " ").take(120)}"
                )
                if (code in 300..399 && loc.isNotBlank()) {
                    val absolute = it.request.url.resolve(loc)?.toString() ?: loc
                    if (absolute.contains("w.buct.edu.cn/login")) return false
                    // 不再把 cwmh 的 ASP.NET_SessionId/yhbh 写回请求：浏览器里它们只存在网关侧，
                    // 由 Wengine 注入；客户端自己带反而可能让网关认为是另一份会话。
                    referer = next
                    next = restoreVpnLocation(absolute)
                    continue
                }
                if (code == 200) {
                    return body.contains("财务网上综合服务平台") ||
                        body.contains("Newindex.aspx") ||
                        body.contains("财务查询系统")
                }
                return false
            }
        }
        return false
    }

    private fun fetchCypt(): Pair<String, String>? {
        val discovered = runCatching {
            client.newCall(
                Request.Builder()
                    .url("$CWMH/dlpt/Newindex.aspx")
                    .header("Cookie", cookieHeaderFor("$CWMH/dlpt/Newindex.aspx"))
                    .get()
                    .build()
            ).execute().use { resp ->
                captureCookies(resp, "$CWMH/dlpt/Newindex.aspx")
                val html = resp.body?.string().orEmpty()
                debug("财务3 Newindex：HTTP ${resp.code} len=${html.length} " +
                    "snippet=${html.replace("\\s+".toRegex(), " ").take(300)}")
                Regex("""(?:href|src)\s*=\s*["']([^"']+)["']|window\.open\(\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .findAll(html)
                    .mapNotNull { match -> match.groupValues.drop(1).firstOrNull { it.isNotBlank() } }
                    .map { raw -> resp.request.url.resolve(raw)?.toString() ?: raw }
                    .filter {
                        it.contains("cwcx", true) || it.contains("jump.aspx", true) || it.contains("iCypt", true)
                    }
                    .distinct()
                    .toList()
                    .also { list -> list.forEach { debug("财务3 Newindex 候选：${it.take(200)}") } }
            }
        }.getOrDefault(emptyList())

        for (url in discovered) {
            followCyptJump(restoreVpnLocation(url), "newindex")?.let { return it }
        }

        val seeds = listOf("yssb", "cwcx", "cwcxf", "yscx", "cwcxx")
        for (seed in seeds) {
            val result = followCyptJump("$CWMH/dlpt/jump.aspx?sysid=$seed", seed)
            if (result != null) return result
        }
        return null
    }

    private fun followCyptJump(seedUrl: String, seed: String): Pair<String, String>? {
        var next = seedUrl
        for (hop in 0 until 6) {
            debug("财务3 sysid=$seed jump#$hop 请求：$next")
            val requestBuilder = Request.Builder()
                .url(next)
                .header("Cookie", cookieHeaderFor(next))
                .get()
            if (hop == 0) {
                requestBuilder.header("Referer", "$CWMH/dlpt/Newindex.aspx")
            }
            val resp = try {
                client.newCall(requestBuilder.build()).execute()
            } catch (e: com.buct.course.login.BuctWebVpnAuthRequiredException) {
                // 校外流量下 WebVPN 网关会把 jump.aspx 拦回登录页，这是通道问题，不要伪装成“没有 iCypt”。
                throw e
            } catch (e: IOException) {
                debug("财务3 sysid=$seed jump#$hop 异常：${e.javaClass.simpleName} ${e.message}")
                return null
            }
            captureCookies(resp, next)
            val code = resp.code
            val loc = resp.header("Location").orEmpty()
            val viaVpn = resp.header(com.buct.course.login.BuctWebVpn.HEADER_VIA_WEBVPN) == "1"
            val body = if (code == 200) runCatching { resp.body?.string().orEmpty() }.getOrDefault("") else ""
            val requestUrl = resp.request.url
            resp.close()
            debug("财务3 sysid=$seed jump#$hop：HTTP $code viaWebVpn=$viaVpn " +
                "loc=${loc.take(300)} body=${body.replace("\\s+".toRegex(), " ").take(220)}")

            if (code in 300..399 && loc.isNotBlank()) {
                val absolute = requestUrl.resolve(loc)?.toString() ?: loc
                val icypt = paramOf(absolute, "iCypt")
                val stamp = paramOf(absolute, "iStamp")
                if (icypt.isNotBlank() && stamp.isNotBlank() &&
                    (absolute.contains("gxzhcxzhb", true) || absolute.contains("cwcx.buct.edu.cn", true))
                ) {
                    return icypt to URLDecoder.decode(stamp, "UTF-8")
                }
                next = restoreVpnLocation(absolute)
                if (next.toHttpUrlOrNull()?.host.equals("i.buct.edu.cn", ignoreCase = true)) {
                    debug("财务3 sysid=$seed 跳转到门户，跳过")
                    return null
                }
                continue
            }

            if (code == 200) {
                val cwcxUrl = Regex("""https?://[^"'\s<>]*cwcx[^"'\s<>]*""", RegexOption.IGNORE_CASE)
                    .find(body)?.value
                if (!cwcxUrl.isNullOrBlank() && cwcxUrl != next) {
                    next = cwcxUrl
                    continue
                }
                if (!next.contains("gxzhcxzhb/login", true)) {
                    next = "$CWCX/gxzhcxzhb/login"
                    continue
                }
            }
            return null
        }
        return null
    }

    private fun loginCwcx(userId: String, iCypt: String, iStamp: String) {
        val form = buildString {
            append("username=").append(URLEncoder.encode(userId, "UTF-8"))
            append("&password=").append(URLEncoder.encode(iCypt, "UTF-8"))
            append("&stamp=").append(URLEncoder.encode(iStamp, "UTF-8"))
            append("&yzm=yzm")
        }
        client.newCall(
            Request.Builder()
                .url("$CWCX/api-zhcx/login")
                .header("Cookie", cookieHeaderFor("$CWCX/"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Referer", "$CWCX/gxzhcxzhb/login")
                .post(form.toRequestBody(FORM_MEDIA))
                .build()
        ).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw FinanceAuthException("财务登录失败（HTTP ${resp.code}）")
            val root = runCatching { JSONObject(body) }.getOrElse {
                throw FinanceAuthException("财务登录响应异常")
            }
            if (root.optInt("code", -1) != 200) {
                throw FinanceAuthException("财务登录失败：${root.optString("message", "未知错误")}")
            }
            val data = root.optJSONObject("data") ?: throw FinanceAuthException("财务登录未返回数据")
            val token = data.optString("token", "")
            val jsid = resp.headers("Set-Cookie")
                .firstOrNull { it.startsWith("JSESSIONID=") }
                ?.substringBefore(';')?.substringAfter('=').orEmpty()
            if (token.isBlank() || jsid.isBlank()) {
                throw FinanceAuthException("财务登录未返回完整凭据")
            }
            cwcxToken = token
            cwcxJSessionId = jsid
            // JWT 有效期约 25 分钟，提前 1 分钟失效
            tokenExpireAtMs = System.currentTimeMillis() + 24 * 60 * 1000L
            lastFailure = ""
        }
    }

    fun fetchIncome(userId: String, page: Int = 1, limit: Int = 50): List<FinanceIncome> {
        val arr = postList("getStudentSRCX", userId, page, limit)
        val out = ArrayList<FinanceIncome>(arr.length())
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            out += FinanceIncome(
                year = r.optString("nian", "").trim(),
                month = r.optString("yue", "").trim(),
                serialNo = r.optString("lsh", "").trim(),
                item = r.optString("ffxmmc", "").trim(),
                amountYuan = optDouble(r, "je"),
                taxYuan = optDouble(r, "se"),
                actualYuan = optDouble(r, "sfje"),
                inputDate = r.optString("lrrq", "").trim(),
                bankAccount = maskAccount(r.optString("yhzh", "").trim())
            )
        }
        return out
    }

    fun fetchCost(userId: String, page: Int = 1, limit: Int = 50): List<FinanceCost> {
        val arr = postList("getStudentCost", userId, page, limit)
        val out = ArrayList<FinanceCost>(arr.length())
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            out += FinanceCost(
                period = r.optString("sfqjmc", "").trim(),
                itemCode = r.optString("sfxmmc", "").trim(),
                itemName = r.optString("sfxmmc", "").trim(),
                shouldYuan = optDouble(r, "yjje"),
                actualYuan = optDouble(r, "sjje"),
                reduceYuan = optDouble(r, "jmje"),
                oweYuan = optDouble(r, "qfje")
            )
        }
        return out
    }

    /**
     * 学籍信息里的身份证号（`sfzh`）。
     * 只用于推导校园卡默认查询密码，不展示、不落盘。
     */
    fun fetchStudentIdCard(): String? {
        val root = postObject("getStudentInfo", null)
        val r = root.optJSONArray("data")?.optJSONObject(0) ?: return null
        return Regex("""\d{17}[\dXx]""").find(r.optString("sfzh", ""))?.value?.uppercase()
    }

    fun fetchStudent(): FinanceStudent? {
        val root = postObject("getStudentInfo", null)
        val arr = root.optJSONArray("data") ?: return null
        val r = arr.optJSONObject(0) ?: return null
        return FinanceStudent(
            name = r.optString("xm", "").trim(),
            studentId = r.optString("xh", "").trim(),
            gender = r.optString("xb", "").trim(),
            college = r.optString("bmmc", "").trim(),
            major = r.optString("zymc", "").trim(),
            clazz = r.optString("bjmc", "").trim(),
            status = r.optString("xsztmc", "").trim(),
            bankAccount = maskAccount(r.optString("yhzh", "").trim())
        )
    }

    // ---------------- 内部 ----------------

    private fun postList(api: String, userId: String, page: Int, limit: Int): org.json.JSONArray {
        val body = JSONObject().apply {
            put("userId", userId)
            put("currentPage", page.coerceAtLeast(1))
            put("limit", limit.coerceIn(1, 100))
        }.toString()
        val root = postObject(api, body)
        return root.optJSONObject("data")?.optJSONArray("data") ?: org.json.JSONArray()
    }

    private fun postObject(api: String, body: String?): JSONObject {
        requireSession()
        val builder = Request.Builder()
            .url("$CWCX/api-zhcx/$api")
            .header("Content-Type", "application/json")
            .header("Referer", "$CWCX/zl/tjtb")
            .post((body ?: "{}").toRequestBody(JSON_MEDIA))
        if (cwcxJSessionId.isNotBlank()) builder.header("Cookie", "JSESSIONID=$cwcxJSessionId")
        if (cwcxToken.isNotBlank()) builder.header("Authorization", "Bearer $cwcxToken")
        return client.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(text) }.getOrElse {
                throw IOException("财务接口响应异常（HTTP ${resp.code}）")
            }
            if (root.optInt("code", -1) != 200) {
                if (resp.code == 401 || root.optInt("code") == 401) {
                    cwcxToken = ""
                    cwcxJSessionId = ""
                }
                throw IOException("财务接口失败：${root.optString("message", "未知错误")}")
            }
            root
        }
    }

    private fun requireSession() {
        if (!hasSession()) throw FinanceAuthException("财务会话已失效，请重新登录")
    }

    private fun cookieHeaderFor(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return ""
        val cookies = runCatching {
            val byName = LinkedHashMap<String, String>()
            // 同名的 ASP.NET_SessionId 可能同时存在 / 与 /dlpt 两条，优先更具体的路径。
            cookieJar.loadForRequest(parsed)
                .filterNot { it.name.equals("refresh", ignoreCase = true) }
                .sortedByDescending { it.path.length }
                .forEach { cookie ->
                    if (!byName.containsKey(cookie.name)) byName[cookie.name] = cookie.value
                }
            byName.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }.getOrDefault("")
        return cookies
    }

    /**
     * WebVPN 的响应 URL 是 w.buct.edu.cn，OkHttp 自带的 CookieJar 会把 Set-Cookie 记到网关域，
     * 业务域的下一次请求就拿不到 ASP.NET_SessionId / yhbh。这里按原始业务 URL 再存一遍。
     */
    private fun captureCookies(resp: Response, originalUrl: String) {
        com.buct.course.login.BuctWebVpn.captureZteCid(resp.headers("Set-Cookie"))
        val target = originalUrl.toHttpUrlOrNull() ?: return
        val cookies = resp.headers("Set-Cookie").mapNotNull { raw ->
            if (raw.substringBefore('=').trim().equals("refresh", ignoreCase = true)) return@mapNotNull null
            // 网关会把 Domain 改写成 w.buct.edu.cn；去掉 Domain 后按业务域重新落 Cookie。
            val cleaned = raw.replace(Regex("""(?i);\s*domain=[^;]*"""), "")
            runCatching { Cookie.parse(target, cleaned) }.getOrNull()
        }
        if (cookies.isNotEmpty()) cookieJar.saveFromResponse(target, cookies)
    }

    /**
     * 把 Wengine 网关侧保存的业务 Cookie 取回并落到业务域。
     * 只记录名字，不打印值。
     */
    private fun importGatewayCookies(host: String, path: String, originalUrl: String) {
        val map = com.buct.course.login.BuctWebVpn.fetchGatewayCookies(host, path)
        if (map.isEmpty()) {
            debug("财务2 网关Cookie：空")
            return
        }
        val target = originalUrl.toHttpUrlOrNull() ?: return
        val cookies = map.mapNotNull { (name, value) ->
            runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .domain(target.host)
                    .path("/")
                    .build()
            }.getOrNull()
        }
        if (cookies.isNotEmpty()) cookieJar.saveFromResponse(target, cookies)
        debug("财务2 网关Cookie：${map.keys.joinToString(",")}")
    }

    /** WebVPN 改写后的 Location 可能只有 host 段（没有真实 path），先还原再请求。 */
    private fun restoreVpnLocation(raw: String): String {
        val url = raw.toHttpUrlOrNull() ?: return raw
        com.buct.course.login.BuctWebVpn.fromVpnUrl(url)?.let { return it.toString() }
        if (!url.host.equals(com.buct.course.login.BuctWebVpn.VPN_HOST, ignoreCase = true)) return raw
        val segments = url.pathSegments
        if (segments.size < 2) return raw
        val scheme = if (segments[0].lowercase().startsWith("https")) "https" else "http"
        val host = com.buct.course.login.BuctWebVpn.decryptHost(segments[1]) ?: return raw
        val path = segments.drop(2).joinToString("/")
        return buildString {
            append(scheme).append("://").append(host).append('/')
            if (path.isNotBlank()) append(path)
            url.query?.let { append('?').append(it) }
        }
    }

    private fun paramOf(url: String, key: String): String {
        val idx = url.indexOf("$key=")
        if (idx < 0) return ""
        val rest = url.substring(idx + key.length + 1)
        val end = rest.indexOf('&')
        return if (end < 0) rest else rest.substring(0, end)
    }

    private fun optDouble(o: JSONObject, key: String): Double {
        val raw = o.opt(key) ?: return 0.0
        return when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.replace(",", "").trim().toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
    }

    private fun maskAccount(raw: String): String {
        val s = raw.trim()
        return if (s.length <= 4) s else "****" + s.takeLast(4)
    }
}

/** 从 sidportal Cookie 头里拆出 SOURCEID_TGC 与其余 Cookie。 */
private fun parseSidTgc(cookieHeader: String): Pair<String, String> {
    val parts = cookieHeader.split(';').map { it.trim() }.filter { it.contains('=') }
    val tgc = parts.firstOrNull { it.startsWith("SOURCEID_TGC=") }
        ?.substringAfter('=').orEmpty()
    val rest = parts.filterNot { it.startsWith("SOURCEID_TGC=") }.joinToString("; ")
    return tgc to rest
}

/** 手工拼 sidportal Cookie 头，避免 TGC 在 SOURCEID_TGC 与整串 Cookie 里重复出现。 */
private fun sidCookieHeader(tgc: String, rest: String): String {
    val parts = ArrayList<String>()
    if (tgc.isNotBlank()) parts += "SOURCEID_TGC=$tgc"
    rest.split(';').map { it.trim() }.forEach { part ->
        if (part.isBlank() || part.startsWith("SOURCEID_TGC=")) return@forEach
        if (parts.none { it.substringBefore('=') == part.substringBefore('=') }) parts += part
    }
    return parts.joinToString("; ")
}
