package com.buct.course.toolbox.finance

import okhttp3.Cookie
import com.buct.course.login.BuctWebVpn
import com.buct.course.login.SidSessionVault
import com.buct.course.login.MatchingMemoryCookieJar
import com.buct.course.manager.UserManager
import com.buct.course.manager.SessionToken
import com.buct.course.manager.SyncSettings
import com.buct.course.login.BuctTlsTrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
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
    val bankAccount: String,
    val summary: String = "",
    val project: String = "",
    val department: String = "",
    val note: String = "",
    val voucherDate: String = ""
) {
    /** 旧快照只有发放项目，新数据优先显示能区分同类发放的具体摘要。 */
    val title: String get() = listOf(summary, project, note, item)
        .firstOrNull { it.isNotBlank() && !it.equals("null", true) } ?: "发放记录"

    fun matchesSearch(query: String): Boolean {
        if (query.isBlank()) return true
        val monthKey = year + "-" + month.padStart(2, '0')
        return listOf(item, summary, project, note, department, period, monthKey, inputDate, voucherDate, serialNo)
            .any { it.contains(query, ignoreCase = true) }
    }

    val period: String get() {
        val y = year.toIntOrNull()?.takeIf { it in 1900..2200 }
        val m = month.toIntOrNull()?.takeIf { it in 1..12 }
        return when {
            y == null -> "期间未注明"
            m == null -> "${y}年"
            else -> "${y}年${m}月"
        }
    }
}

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

    private val cookieJar = MatchingMemoryCookieJar()
    @Volatile private var owner: SessionToken? = null
    private var viaWebVpn = false

    private fun cookieValue(host: String, name: String): String? =
        cookieJar.cookiesSetBy(host, 443).lastOrNull { it.name.equals(name, true) }?.value

    /** 预览与详情走同一条只读链。串行保护用户身份以及两套财务会话。 */
    suspend fun refresh(context: android.content.Context, userId: String): FinanceCache.Snapshot {
        val user = UserManager.getInstance()
        val expected = user.sessionState.token
        // 财务只依赖统一认证。另向正方申请教务票会替换课表使用的会话。
        return withContext(Dispatchers.IO) {
            synchronized(sessionLock) {
                fun checkAccount() {
                    ensureActive()
                    if (!SyncSettings.enabled(context)) throw IOException("在线同步已关闭")
                    if (userId.isBlank() || !user.sessionState.isCurrent(expected) || user.studentId.ifBlank { user.username } != userId)
                        throw IOException("登录状态已变更，请重新查询")
                }
                checkAccount()
                if (owner != expected) {
                    clearSession()
                    owner = expected
                }
                fun query(): FinanceCache.Snapshot {
                    viaWebVpn = false
                    if (!hasSession()) {
                        val vault = SidSessionVault.current(context)
                        checkAccount()
                        val cached = vault?.readCookies().orEmpty()
                        val sid = if (parseSidTgc(cached).first.isNotBlank()) cached else {
                            BuctWebVpn.ensureTicket(forceRefresh = true)
                            checkAccount()
                            vault?.readCookies().orEmpty()
                        }
                        loginWithCookieHeader(sid, userId)
                        checkAccount()
                    }
                    val student = fetchStudent()
                    if (!student?.studentId.isNullOrBlank() && student?.studentId != userId) {
                        clearSession()
                        throw IOException("财务返回的账号与当前账号不一致")
                    }
                    checkAccount()
                    val income = readIncomePages { page ->
                        checkAccount()
                        listPage("getStudentSRCX", userId, page, 80)
                    }
                    checkAccount()
                    val cost = fetchCost(userId, limit = 80)
                    checkAccount()
                    if (student == null && income.isEmpty() && cost.isEmpty())
                        throw IOException("财务未返回有效记录，已保留本地数据")
                    FinanceCache.save(context, userId, student, income, cost)
                    return FinanceCache.Snapshot(student, income, cost, System.currentTimeMillis(), viaWebVpn)
                }
                val reuse = hasSession()
                try { query() } catch (expired: FinanceAuthException) {
                    if (!reuse) throw expired
                    clearSession()
                    checkAccount()
                    query()
                }
            }
        }
    }

    /**
     * 不跟随重定向：jump.aspx 需要从 302 的 Location 里取 iCypt。
     * cwmh / cwcx 校外不可直连，与校园卡一样经 [BuctWebVpn] 走「直连优先 + 失败降级 WebVPN」。
     */
    private val client: OkHttpClient by lazy {
        val trust = BuctTlsTrustManager()
        com.buct.course.login.BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .sslSocketFactory(trust.sslSocketFactory(), trust)
                .addInterceptor { chain ->
                    if (owner?.let { UserManager.getInstance().sessionState.isCurrent(it) } != true)
                        throw IOException("登录状态已变更，请重新查询")
                    chain.proceed(chain.request())
                }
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
    private fun debug(message: String) {
        if (com.buct.course.BuildConfig.DEBUG) com.buct.course.util.DiagLog.i("Finance",
            message.substringBefore("loc=").substringBefore("body=").substringBefore("请求：")
                .substringBefore("异常").substringBefore("http").take(72))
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
    private fun loginWithCookieHeader(cookieHeader: String, fallbackUserId: String) {
        val (tgc, rest) = parseSidTgc(cookieHeader)
        login(tgc, rest, fallbackUserId)
    }

    private fun login(tgc: String, sidCookies: String = "", fallbackUserId: String = "") {
        if (tgc.isBlank()) throw FinanceAuthException("缺少统一认证会话，请先登录")
        synchronized(sessionLock) {
            cookieJar.clear()
            cwcxToken = ""
            cwcxJSessionId = ""
            tokenExpireAtMs = 0L

            // 直连时无需 WebVPN，由统一拦截器在校外按需获取票据。
            com.buct.course.login.BuctWebVpn.adoptZteCid(sidCookies)
            // 刚做过一次统一认证登录，TGC 可能已轮换，不能再用调用方传进来的旧值。
            val activeSid = runCatching { com.buct.course.login.BuctWebVpn.sidCookies() }
                .getOrDefault("").ifBlank { sidCookies }
            val (activeTgc, activeRest) = parseSidTgc(activeSid)
            val activeCookieTgc = activeTgc.ifBlank { tgc }
            com.buct.course.login.BuctWebVpn.adoptZteCid(activeSid)
            // 优先复刻浏览器从 WebVPN 门户点“我的财务”的导航链：
            // cwmh caslogin → portal CAS → sidportal（带 TGC 自动出票）→ cwmh。
            // 这条链能让 Wengine 在网关侧建立完整的 cwmh 会话；直接拿 ST 票反而只拿到半个会话。
            // 通道故障无法通过再申请一张 CAS 票修复。仅在门户正常响应但未完成登录时切换入口。
            // OkHttp 在 BridgeInterceptor 中会用匹配到的 CookieJar 内容替换手写 Cookie 头。
            // 先按认证域导入，否则仅有门户的全域标识时，真正的 TGC 不会随请求发出。
            cookieJar.seed(sidCookieHeader(activeCookieTgc, activeRest), "sidportal.buct.edu.cn")
            val portalLogged = loginCwmhViaPortal()
            if (portalLogged) {
                val portalUserId = fallbackUserId.trim()
                if (portalUserId.isBlank()) {
                    lastFailure = "cwmh-portal-no-yhbh"
                    throw FinanceAuthException("财务平台未返回用户编号")
                }
                debug("财务2 cwmh：门户跳转登录成功 userId=${if (portalUserId.isBlank()) "空" else "有"}")
                if (BuctWebVpn.shouldPreferVpn("cwmh.buct.edu.cn")) {
                    importGatewayCookies("cwmh.buct.edu.cn", "/dlpt/Newindex.aspx", "$CWMH/")
                }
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
                cookieJar.seed(sidCookieHeader(tgc, rest), "sidportal.buct.edu.cn")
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
                        .get()
                        .build()
                ).execute().use { resp ->
                    val loc = resp.header("Location").orEmpty()
                    debug("财务1 CAS：HTTP ${resp.code}")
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
            val cwmhTicketUrl = financeCallback(casTicket)
                ?: throw FinanceAuthException("财务登录回调地址无效")
            var viaWebVpn = false
            val hasSession = runCatching {
                client.newCall(
                    Request.Builder()
                        .url(cwmhTicketUrl)
                        .header("Cookie", cookieHeaderFor(cwmhTicketUrl))
                        .get()
                        .build()
                ).execute().use { resp ->
                    viaWebVpn = resp.header(com.buct.course.login.BuctWebVpn.HEADER_VIA_WEBVPN) == "1"
                    val next = resp.header("Location")?.let { resp.request.url.resolve(it) }
                    resp.isRedirect && next?.isHttps == true && next.host == "cwmh.buct.edu.cn" &&
                        !next.encodedPath.contains("login", true)
                }
            }.getOrElse {
                lastFailure = "cwmh-${it.javaClass.simpleName}"
                debug("财务1 cwmh 异常：${it.javaClass.simpleName}")
                throw it
            }
            if (!hasSession) {
                lastFailure = "cwmh-cas-rejected"
                throw FinanceAuthException("财务平台拒绝了统一认证票据")
            }
            val userId = cookieValue("cwmh.buct.edu.cn", "yhbh")
                ?: fallbackUserId.trim().takeIf { viaWebVpn && it.isNotBlank() }
                .orEmpty()
            if (userId.isBlank()) {
                lastFailure = "cwmh-no-yhbh"
                throw FinanceAuthException("财务平台未返回用户编号")
            }

            debug("财务2 cwmh：通过 viaWebVpn=$viaWebVpn userId=${if (userId.isBlank()) "空" else "有"}")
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
            if (BuctWebVpn.shouldPreferVpn("cwcx.buct.edu.cn")) {
                importGatewayCookies("cwcx.buct.edu.cn", "/api-zhcx/", "$CWCX/")
            }
            val jsid = cookieValue("cwcx.buct.edu.cn", "JSESSIONID").orEmpty()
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
        debug("财务4 cwcx：登录成功")
    }

    /**
     * 从 cwmh caslogin 开始，按浏览器导航顺序走完整条 CAS 链。
     * 只使用 GET，不提交任何表单；sidportal 那一步靠已有 TGC 自动出票。
     */
    private fun loginCwmhViaPortal(): Boolean {
        var next = "$CWMH/dlpt/caslogin.aspx"
        var referer = "$CWMH/"
        for (hop in 0 until 10) {
            val url = next.toHttpUrlOrNull() ?: return false
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.host !in setOf("cwmh.buct.edu.cn", "cwcx.buct.edu.cn", "portal.buct.edu.cn",
                    "sidportal.buct.edu.cn", "i.buct.edu.cn")) return false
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
            val resp = client.newCall(builder.get().build()).execute()
            resp.use {
                val code = it.code
                val loc = it.header("Location").orEmpty()
                if (code >= 500) throw IOException("财务门户暂时不可用（HTTP $code）")
                val body = if (code == 200) it.body?.string().orEmpty() else ""
                debug("财务1 门户跳转#$hop HTTP $code host=${url.host}")
                if (code in 300..399 && loc.isNotBlank()) {
                    val target = BuctWebVpn.businessLocation(url, loc) ?: return false
                    if (target.host == BuctWebVpn.VPN_HOST) return false
                    // 不把跳转参数中的一次性票据通过 Referer 发送给下一个站点。
                    referer = url.newBuilder().query(null).fragment(null).build().toString()
                    next = target.toString()
                    continue
                }
                if (code == 200) {
                    return url.host == "cwmh.buct.edu.cn" && (body.contains("财务网上综合服务平台") ||
                        body.contains("Newindex.aspx") || body.contains("财务查询系统"))
                }
                return false
            }
        }
        return false
    }

    private fun fetchCypt(): Pair<String, String>? {
        val discovered = client.newCall(
            Request.Builder()
                .url("$CWMH/dlpt/Newindex.aspx")
                .header("Cookie", cookieHeaderFor("$CWMH/dlpt/Newindex.aspx"))
                .get()
                .build()
        ).execute().use { resp ->
            if (resp.code >= 500) throw IOException("财务门户暂时不可用（HTTP ${resp.code}）")
            val html = resp.body?.string().orEmpty()
            debug("财务3 Newindex HTTP ${resp.code} len=${html.length}")
            Regex("""(?:href|src)\s*=\s*["']([^"']+)["']|window\.open\(\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { match -> match.groupValues.drop(1).firstOrNull { it.isNotBlank() } }
                .mapNotNull { raw -> BuctWebVpn.businessLocation(resp.request.url, raw.replace("&amp;", "&")) }
                .filter { it.host == "cwcx.buct.edu.cn" ||
                    it.host == "cwmh.buct.edu.cn" && it.encodedPath.endsWith("/jump.aspx", true) }
                .distinct()
                .toList()
        }

        for (url in discovered) {
            followCyptJump(url.toString(), "newindex")?.let { return it }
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
            val target = next.toHttpUrlOrNull() ?: return null
            if (!target.isFinanceOrigin()) return null
            financeJump(target)?.let { return it }
            val requestBuilder = Request.Builder()
                .url(next)
                .header("Cookie", cookieHeaderFor(next))
                .get()
            if (hop == 0) {
                requestBuilder.header("Referer", "$CWMH/dlpt/Newindex.aspx")
            }
            val resp = client.newCall(requestBuilder.build()).execute()
            val code = resp.code
            val loc = resp.header("Location").orEmpty()
            val viaVpn = resp.header(BuctWebVpn.HEADER_VIA_WEBVPN) == "1"
            val body = resp.use { if (code == 200) it.body?.string().orEmpty() else "" }
            if (code >= 500) throw IOException("财务查询暂时不可用（HTTP $code）")
            debug("财务3 sysid=$seed jump#$hop HTTP $code viaWebVpn=$viaVpn")
            if (code in 300..399 && loc.isNotBlank()) {
                val resolved = BuctWebVpn.businessLocation(target, loc) ?: return null
                financeJump(resolved)?.let { return it }
                next = resolved.toString()
                continue
            }

            if (code == 200) {
                val cwcxUrl = Regex("""https?://[^"'\s<>]*cwcx[^"'\s<>]*""", RegexOption.IGNORE_CASE)
                    .find(body)?.value
                if (!cwcxUrl.isNullOrBlank() && cwcxUrl != next) {
                    next = cwcxUrl.replace("&amp;", "&")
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
            if (resp.header(BuctWebVpn.HEADER_VIA_WEBVPN) == "1") {
                importGatewayCookies("cwcx.buct.edu.cn", "/api-zhcx/login", "$CWCX/")
            }
            val jsid = cookieValue("cwcx.buct.edu.cn", "JSESSIONID").orEmpty()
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

    /** 服务端按 count 分页。同一月的同名条目不能按名称、金额或日期去重。 */
    internal fun readIncomePages(fetch: (Int) -> JSONObject): List<FinanceIncome> {
        val result = mutableListOf<FinanceIncome>()
        val seen = mutableSetOf<List<FinanceIncome>>()
        var total: Int? = null
        fun incomplete(): Nothing = throw IOException("财务发放明细不完整，已保留本地数据")
        for (page in 1..100) {
            val payload = fetch(page)
            val count = payload.optInt("count", -1).takeIf { it >= 0 }
            if (page == 1) total = count
            if (count != null && total != count) incomplete()
            val rows = payload.optJSONArray("data") ?: incomplete()
            val items = List(rows.length()) { parseIncome(rows.optJSONObject(it) ?: incomplete()) }
            if (!seen.add(items)) incomplete()
            result.addAll(items)
            val expected = total ?: return result
            if (result.size == expected) return result
            if (items.isEmpty() || result.size > expected) incomplete()
        }
        incomplete()
    }

    private val longIdentifier = Regex("""\d{15,}[Xx]?""")
    private val calendarDate = Regex("""^(\d{4})[-/]?(\d{2})[-/]?(\d{2})(?:[ T].*)?$""")

    private fun parseIncome(row: JSONObject): FinanceIncome {
        fun value(key: String): String = row.optString(key, "").trim()
            .takeUnless { it.equals("null", true) || it == "--" || it == "-" }.orEmpty()
        fun detail(key: String) = value(key).replace(longIdentifier, "****")
        fun date(key: String): String {
            val raw = value(key)
            val match = calendarDate.matchEntire(raw) ?: return raw
            return match.groupValues.drop(1).joinToString("-")
        }
        return FinanceIncome(
            year = value("nian"),
            month = value("yue"),
            serialNo = value("lsh"),
            item = detail("ffxmmc"),
            amountYuan = optDouble(row, "je"),
            taxYuan = optDouble(row, "se"),
            actualYuan = optDouble(row, "sfje"),
            inputDate = date("lrrq"),
            bankAccount = maskAccount(value("yhzh").ifBlank { value("yhzh_") }),
            summary = detail("zy"),
            project = detail("xmmc"),
            department = detail("bmmc"),
            note = detail("bz"),
            voucherDate = date("pzrq")
        )
    }

    fun fetchCost(userId: String, page: Int = 1, limit: Int = 50): List<FinanceCost> {
        val arr = listPage("getStudentCost", userId, page, limit).getJSONArray("data")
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

    private fun listPage(api: String, userId: String, page: Int, limit: Int): JSONObject {
        val user = UserManager.getInstance()
        if (userId.isBlank() || user.studentId.ifBlank { user.username } != userId ||
            !user.sessionState.isCurrent(owner)) throw IOException("登录状态已变更，请重新查询")
        val body = JSONObject().apply {
            put("userId", userId)
            put("currentPage", page.coerceAtLeast(1))
            put("limit", limit.coerceIn(1, 100))
        }.toString()
        val root = postObject(api, body)
        return root.optJSONObject("data") ?: throw IOException("财务记录格式异常，已保留本地数据")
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
            if (resp.code in setOf(401, 403, 901) || resp.isRedirect ||
                resp.header("Content-Type").orEmpty().contains("html", true)) {
                clearSession()
                throw FinanceAuthException("财务登录已过期")
            }
            if (!resp.isSuccessful) throw IOException("财务查询失败（HTTP ${resp.code}）")
            val root = runCatching { JSONObject(text) }.getOrElse {
                throw IOException("财务接口响应异常（HTTP ${resp.code}）")
            }
            if (root.optInt("code", -1) != 200) {
                if (resp.code == 401 || root.optInt("code") == 401) {
                    clearSession()
                    throw FinanceAuthException("财务登录已过期")
                }
                throw IOException("财务接口失败：${root.optString("message", "未知错误")}")
            }
            if (resp.header(BuctWebVpn.HEADER_VIA_WEBVPN) == "1") viaWebVpn = true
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
                    .hostOnlyDomain(target.host)
                    .secure()
                    .path("/")
                    .build()
            }.getOrNull()
        }
        if (cookies.isNotEmpty()) cookieJar.saveFromResponse(target, cookies)
        debug("财务2 网关业务会话数量：${cookies.size}")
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

private fun HttpUrl.isFinanceOrigin() = isHttps && port == 443 && username.isEmpty() && password.isEmpty() &&
    host in setOf("cwmh.buct.edu.cn", "cwcx.buct.edu.cn")

/** 只接受财务查询站点签发的跳转参数。编码后的加号、斜线、等号不能在 POST 前再编码两次。 */
internal fun financeJump(url: HttpUrl): Pair<String, String>? {
    if (!url.isFinanceOrigin() || url.host != "cwcx.buct.edu.cn" ||
        !url.encodedPath.trimEnd('/').equals("/gxzhcxzhb/login", true)) return null
    // 旧门户直接拼接 Base64；其中的字面加号也属于数据。
    val query = url.encodedQuery?.replace("+", "%2B") ?: return null
    val params = url.newBuilder().encodedQuery(query).build()
    val cypt = params.queryParameterValues("iCypt").singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
    val stamp = params.queryParameterValues("iStamp").singleOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return cypt to stamp
}

internal fun financeCallback(location: String): String? {
    val base = "https://cwmh.buct.edu.cn/dlpt/caslogin.aspx".toHttpUrlOrNull()!!
    val target = BuctWebVpn.businessLocation(base, location) ?: return null
    return target.takeIf {
        it.isHttps && it.host == base.host && it.port == base.port && it.username.isEmpty() && it.password.isEmpty() &&
            it.encodedPath.equals(base.encodedPath, true) && !it.queryParameter("ticket").isNullOrBlank()
    }?.toString()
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
