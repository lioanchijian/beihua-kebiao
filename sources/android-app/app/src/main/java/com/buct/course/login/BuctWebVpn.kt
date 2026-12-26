package com.buct.course.login

import android.os.SystemClock
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 校外访问校内系统时无法建立或刷新 WebVPN（w.buct.edu.cn）统一身份认证会话。
 */
class BuctWebVpnAuthRequiredException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * 北化 WebVPN（w.buct.edu.cn，Wengine 网关）URL 编解码、按需认证与降级状态管理。
 *
 * 用于仅限校内/VPN 访问的业务域（财务、第二课堂、校园卡、门户、GMIS 等）。
 * - 直连失败（连接/超时/DNS/路由不可达）后，自动通过统一身份认证（sidportal）换取
 *   wengine_vpn_ticketw_buct_edu_cn 并改写请求走 https://w.buct.edu.cn/{scheme}/{hexHost}/...；
 * - 不直接依赖上层 store/sync/ui 或 data.session，由 Application 注入 sidportal 读写回调。
 */
object BuctWebVpn {
    const val VPN_HOST = "w.buct.edu.cn"
    const val VPN_BASE = "https://w.buct.edu.cn"
    const val VPN_COOKIE_NAME = "wengine_vpn_ticketw_buct_edu_cn"
    const val HEADER_VIA_WEBVPN = "X-Buct-Via-WebVpn"

    private const val SID_PORTAL_HOST = "sidportal.buct.edu.cn"
    private const val SID_PORTAL_BASE = "https://sidportal.buct.edu.cn"
    private const val CRYPT_KEY = "wrdvpnisthebest!"
    private const val CRYPT_IV = "wrdvpnisthebest!"

    private const val TICKET_SOFT_TTL_MS = 1_800_000L
    private const val RELOGIN_FAILURE_COOLDOWN_MS = 30_000L
    const val SID_PORTAL_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/139.0.0.0 Mobile Safari/537.36"

    // tree 的在线状态以出口 IP 认人。任何经 WebVPN 的结果都不能用于查询本机。
    val CAMPUS_ONLY_HOSTS: Set<String> = setOf(
        "scs.buct.edu.cn",
        "eapi.buct.edu.cn",
        "ecard.buct.edu.cn",
        "gmis.buct.edu.cn",
        "i.buct.edu.cn",
        "mnews.buct.edu.cn",
        "cwmh.buct.edu.cn",
        "cwcx.buct.edu.cn"
    )

    private val keyBytes = CRYPT_KEY.toByteArray(Charsets.US_ASCII)
    private val ivBytes = CRYPT_IV.toByteArray(Charsets.US_ASCII)

    @Volatile
    private var readSidCookiesFn: (() -> String)? = null

    @Volatile
    private var saveSidCookiesFn: ((String) -> Unit)? = null

    @Volatile
    private var readSavedCredentialsFn: (() -> Pair<String, CharArray>?)? = null

    @Volatile
    private var readVpnTicketFn: (() -> String)? = null

    @Volatile
    private var saveVpnTicketFn: ((String) -> Unit)? = null

    private val ticketLock = Any()

    @Volatile
    private var cachedTicket: String = ""

    @Volatile
    private var ticketFetchedAtMs: Long = 0L

    /**
     * Wengine 的客户端标识。浏览器从 `/login` 拿到后每次请求都带着；
     * App 之前丢了它，网关侧会话无法和票绑定，表现为 cwmh 登录后 Newindex 立刻被踢。
     */
    @Volatile
    private var zteCid: String = ""

    /** Wengine 的会话刷新令牌；默认不主动追加，保持旧请求行为。 */
    @Volatile
    private var refreshCookie: String = ""

    private val routes = CampusRoutes(SystemClock::elapsedRealtime)
    private var networkInfo: () -> CampusRoutes.Network = { CampusRoutes.Network() }

    @Volatile
    private var lastReloginFailureMs: Long = 0L

    @Volatile
    private var lastReloginFailureReason: String = ""

    @Volatile
    var lastFailureReason: String = ""
        private set

    private val vpnHttpClient: OkHttpClient by lazy {
        val trustManager = BuctTlsTrustManager()
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .sslSocketFactory(trustManager.sslSocketFactory(), trustManager)
            .dns(BuctDns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun configure(
        readSidCookies: () -> String,
        saveSidCookies: (String) -> Unit,
        readSavedCredentials: () -> Pair<String, CharArray>?,
        readVpnTicket: () -> String = { "" },
        saveVpnTicket: (String) -> Unit = {},
        currentAccount: () -> String = { "" }
    ) {
        readSidCookiesFn = readSidCookies
        saveSidCookiesFn = saveSidCookies
        readSavedCredentialsFn = readSavedCredentials
        readVpnTicketFn = readVpnTicket
        saveVpnTicketFn = saveVpnTicket
        accountKey = currentAccount
    }

    /** 只读网络句柄与传输类型，不需要 SSID、定位、后台监听或额外探测请求。 */
    fun init(context: android.content.Context) {
        val manager = context.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)
        networkInfo = {
            runCatching {
                val network = manager?.activeNetwork
                val caps = network?.let { manager.getNetworkCapabilities(it) }
                CampusRoutes.Network(network?.networkHandle ?: 0,
                    caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
                        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
            }.getOrDefault(CampusRoutes.Network())
        }
    }

    internal fun network() = networkInfo()

    /** 当前统一身份认证 Cookie 快照（含 SOURCEID_TGC）。 */
    fun sidCookies(): String = readSidCookiesFn?.invoke().orEmpty()

    /** 最近一次换票失败原因，成功时为空。 */
    fun lastFailure(): String = lastFailureReason

    /** 给业务 OkHttpClient 统一挂上 WebVPN 请求/网络拦截器。 */
    fun wrap(client: OkHttpClient): OkHttpClient {
        if (client.interceptors.any { it is BuctWebVpnInterceptor }) return client
        return client.newBuilder()
            .addInterceptor(BuctWebVpnInterceptor(client.cookieJar))
            .addNetworkInterceptor(BuctWebVpnNetworkInterceptor())
            .build()
    }

    private var accountKey: () -> String = { "" }
    private var ticketOwner: String? = null

    internal fun owner(): String = accountKey()

    private fun checkOwner() {
        val current = owner()
        if (ticketOwner != current) {
            clearSession()
            ticketOwner = current
        }
    }

    internal fun renewRejected(ticket: String): String? = synchronized(ticketLock) {
        checkOwner()
        if (cachedTicket.isNotBlank() && cachedTicket != ticket) cachedTicket
        else ensureTicket(forceRefresh = true)
    }

    private fun saveSidCookiesIfAuthenticated(rawCookies: String) {
        if (ticketOwner == owner()) updateSidCookies(rawCookies)
    }

    fun updateSidCookies(cookieHeader: String) {
        val trimmed = cookieHeader.trim()
        if (trimmed.isNotBlank() && trimmed.contains("SOURCEID_TGC=", ignoreCase = true)) {
            saveSidCookiesFn?.invoke(trimmed)
            lastReloginFailureMs = 0L
            lastReloginFailureReason = ""
        }
    }

    fun updateTicket(ticket: String) {
        val trimmed = ticket.trim()
        if (trimmed.isEmpty() || trimmed.equals("deleteMe", ignoreCase = true)) return
        synchronized(ticketLock) {
            checkOwner()
            cachedTicket = trimmed
            ticketFetchedAtMs = SystemClock.elapsedRealtime()
            lastReloginFailureMs = 0L
            lastReloginFailureReason = ""
            lastFailureReason = ""
            if (ticketOwner == owner()) saveVpnTicketFn?.invoke(trimmed)
        }
    }

    fun hasCachedTicket(): Boolean = synchronized(ticketLock) {
        checkOwner()
        cachedTicket.isNotBlank() || readVpnTicketFn?.invoke().orEmpty().isNotBlank()
    }

    fun isCampusOnlyHost(host: String): Boolean =
        host.trim().lowercase(Locale.ROOT) in CAMPUS_ONLY_HOSTS

    fun userAgentFor(url: HttpUrl, businessUa: String): String =
        if (url.host.equals(SID_PORTAL_HOST, ignoreCase = true) ||
            url.host.equals("portal.buct.edu.cn", ignoreCase = true)
        ) {
            SID_PORTAL_UA
        } else {
            businessUa
        }

    // 仅自服务网页可以经由经过认证的 WebVPN 访问，禁止把本机状态接口转至网关。
    internal fun isNetworkSelfService(url: HttpUrl): Boolean =
        url.host == "tree.buct.edu.cn" && url.scheme == "http" && url.port == 8800 &&
            url.username.isBlank() && url.password.isBlank() &&
            url.encodedPath in setOf("/", "/home", "/login", "/site/login", "/site/captcha")

    fun isCampusOnlyUrl(url: HttpUrl): Boolean = isCampusOnlyHost(url.host) || isNetworkSelfService(url)

    internal fun route(host: String, network: CampusRoutes.Network) = routes.route(host, network)

    fun shouldPreferVpn(host: String) = isCampusOnlyHost(host) && route(host, network()) == CampusRoutes.Path.VPN

    fun markDirectFailed(host: String) = routes.record(host, network(), CampusRoutes.Path.VPN)

    internal fun rememberRoute(host: String, network: CampusRoutes.Network, path: CampusRoutes.Path) {
        if (network == networkInfo()) routes.record(host, network, path)
    }

    fun clearPreferVpn(host: String? = null) = routes.clear(host)

    fun clearSession() {
        synchronized(ticketLock) {
            cachedTicket = ""
            ticketFetchedAtMs = 0L
            zteCid = ""
            refreshCookie = ""
            routes.clear()
            lastReloginFailureMs = 0L
            lastReloginFailureReason = ""
            lastFailureReason = ""
        }
    }

    /** Wengine 返回业务域的 Cookie 头。不能将登录 HTML、网关票或其他账号的迟到响应种入业务域。 */
    internal fun gatewayCookies(text: String, expectedOwner: String): Map<String, String> {
        if (expectedOwner != owner() || text.isBlank() || text.trimStart().startsWith("<")) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (part in text.trim().split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (!cookieName.matches(name) || value.isEmpty() || value.any { it.code !in 32..126 }) continue
            if (name.lowercase(Locale.ROOT) in gatewayOnlyCookies) continue
            result.putIfAbsent(name, value)
        }
        return result
    }

    private val cookieName = Regex("""[a-zA-Z0-9!#$%&'*+.^_`|~-]+""")
    internal val gatewayOnlyCookies = setOf(VPN_COOKIE_NAME, "_zte_cid_", "refresh")

    /**
     * Wengine 网关会把业务系统的 Cookie 存在网关侧，通过 `/wengine-vpn/cookie` 下发。
     * cwmh 的 ASP.NET_SessionId / yhbh 不在 Set-Cookie 里，必须主动取一次，否则
     * caslogin 成功后紧接着访问 Newindex 又会被踢回登录页。
     */
    fun fetchGatewayCookies(host: String, path: String): Map<String, String> {
        if (!isCampusOnlyHost(host)) return emptyMap()
        val expectedOwner = owner()
        val ticket = ensureTicket(forceRefresh = false)?.trim().orEmpty()
        if (ticket.isBlank() || expectedOwner != owner()) return emptyMap()
        val url = "$VPN_BASE/wengine-vpn/cookie".toHttpUrl().newBuilder()
            .addQueryParameter("method", "get")
            .addQueryParameter("host", host.trim().lowercase(Locale.ROOT))
            .addQueryParameter("scheme", "https")
            .addQueryParameter("path", path)
            .addQueryParameter("vpn_timestamp", System.currentTimeMillis().toString())
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", SID_PORTAL_UA)
            .header("Cookie", vpnCookieHeader(null, ticket))
            .header("Referer", "$VPN_BASE/")
            .get()
            .build()
        return runCatching {
            vpnHttpClient.newCall(req).execute().use { resp ->
                if (expectedOwner != owner() || !resp.isSuccessful || isVpnLoginRedirect(resp)) return@use emptyMap()
                // cookie API 也可能轮换网关票；不更新的话，紧接着的 Newindex 会拿旧票被踢。
                updateTicketFromResponse(resp, ticket)
                val text = resp.body?.string().orEmpty()
                if (text.isBlank()) {
                    com.buct.course.util.DiagLog.i(
                        "WebVpn",
                        "gateway-cookie $host code=${resp.code} len=${text.length}"
                    )
                    return@use emptyMap()
                }
                gatewayCookies(text, expectedOwner)
            }
        }.getOrDefault(emptyMap())
    }

    fun isDirectNetworkFailure(error: Throwable): Boolean {
        val causes = generateSequence(error) { it.cause }.take(6).toList()
        // 财务域在校外可能在握手时直接断开。只对传输中断改走独立校验的 HTTPS 网关。
        if (causes.any { it is java.security.cert.CertificateException || it is javax.net.ssl.SSLPeerUnverifiedException })
            return false
        return causes.any { it is ConnectException || it is SocketTimeoutException || it is UnknownHostException ||
            it is NoRouteToHostException || it is SocketException } ||
            (error is javax.net.ssl.SSLHandshakeException && causes.any { it is java.io.EOFException })
    }

    fun encryptHost(host: String): String {
        val plain = host.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CFB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        val encrypted = cipher.doFinal(plain)
        return toLowerHex(ivBytes) + toLowerHex(encrypted)
    }

    fun decryptHost(hexToken: String): String? {
        val clean = hexToken.trim()
        if (clean.length <= 32 || clean.length % 2 != 0) return null
        val tokenIv = hexToBytes(clean.substring(0, 32)) ?: return null
        val ct = hexToBytes(clean.substring(32)) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/CFB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(tokenIv))
            val plain = String(cipher.doFinal(ct), Charsets.UTF_8).trim()
            plain.takeIf { h ->
                h.isNotEmpty() && !h.any { ch -> ch <= ' ' || ch == '/' || ch == '\\' }
            }
        }.getOrNull()
    }

    fun toVpnUrl(original: HttpUrl): HttpUrl {
        if (original.host.equals(VPN_HOST, ignoreCase = true)) return original
        val scheme = original.scheme.lowercase(Locale.ROOT)
        val defaultPort = if (scheme == "https") 443 else 80
        val protoSeg = if (original.port == defaultPort) scheme else "$scheme-${original.port}"
        val encHost = encryptHost(original.host)
        val querySuffix = original.encodedQuery?.let { "?$it" }.orEmpty()
        val fragmentSuffix = original.encodedFragment?.let { "#$it" }.orEmpty()
        return "$VPN_BASE/$protoSeg/$encHost${original.encodedPath}$querySuffix$fragmentSuffix".toHttpUrl()
    }

    fun fromVpnUrl(vpnUrl: HttpUrl): HttpUrl? {
        if (!vpnUrl.host.equals(VPN_HOST, ignoreCase = true)) return null
        val path = vpnUrl.encodedPath
        if (!path.startsWith("/")) return null
        val trimmed = path.substring(1)
        val firstSlash = trimmed.indexOf('/')
        if (firstSlash <= 0) return null
        val protoSeg = trimmed.substring(0, firstSlash).lowercase(Locale.ROOT)
        val restAfterProto = trimmed.substring(firstSlash + 1)
        val secondSlash = restAfterProto.indexOf('/')
        val encHost = if (secondSlash < 0) restAfterProto else restAfterProto.substring(0, secondSlash)
        val restPath = if (secondSlash < 0) "/" else restAfterProto.substring(secondSlash)

        val scheme: String
        val port: Int?
        when {
            protoSeg == "http" -> {
                scheme = "http"
                port = null
            }
            protoSeg == "https" -> {
                scheme = "https"
                port = null
            }
            protoSeg.startsWith("http-") -> {
                scheme = "http"
                port = protoSeg.removePrefix("http-").toIntOrNull() ?: return null
            }
            protoSeg.startsWith("https-") -> {
                scheme = "https"
                port = protoSeg.removePrefix("https-").toIntOrNull() ?: return null
            }
            else -> return null
        }
        if (port != null && port !in 1..65535) return null
        val host = decryptHost(encHost) ?: return null

        return runCatching {
            HttpUrl.Builder()
                .scheme(scheme)
                .host(host)
                .apply { if (port != null) port(port) }
                .encodedPath(restPath)
                .encodedQuery(vpnUrl.encodedQuery)
                .encodedFragment(vpnUrl.encodedFragment)
                .build()
        }.getOrNull()
    }

    /** Header 和 HTML 都可能出现网关根相对链接；普通相对地址仍属于业务站点。 */
    internal fun businessLocation(base: HttpUrl, location: String): HttpUrl? {
        val raw = location.trim().takeIf { it.isNotEmpty() } ?: return null
        val resolved = if (vpnPath.containsMatchIn(raw)) VPN_BASE.toHttpUrl().resolve(raw)
            else base.resolve(raw)
        return resolved?.let { fromVpnUrl(it) ?: it }
    }

    private val vpnPath = Regex("^/https?(?:-[0-9]+)?/")

    fun isVpnLoginRedirect(response: Response): Boolean {
        if (response.request.url.host != VPN_HOST) return false
        if (response.code == 200 && response.header("Content-Type").orEmpty().contains("html", true)) {
            val html = runCatching { response.peekBody(32_768).string().lowercase() }.getOrDefault("")
            return ("webvpn" in html || "wengine-vpn" in html) &&
                ("login-page-flowkey" in html || "name=\"password\"" in html || "cas_login=true" in html && "<form" in html)
        }
        if (response.code !in 300..399) return false
        val loc = response.header("Location")?.trim().orEmpty()
        if (loc.isEmpty()) return false
        val requestUrl = response.request.url
        val businessViaVpn = fromVpnUrl(requestUrl) != null
        if (loc.startsWith("/login?cas_login=", true) || loc.startsWith("/wengine-vpn/login", true)) return true
        // 业务系统自己返回的相对跳转（如 cwmh 的 /login）不是 WebVPN 登录页。
        if (businessViaVpn && !vpnPath.containsMatchIn(loc) && !loc.startsWith("//") && !loc.startsWith("http://", true) && !loc.startsWith("https://", true)) {
            return false
        }
        val resolved = requestUrl.resolve(loc) ?: return false
        if (resolved.host.equals(VPN_HOST, ignoreCase = true) &&
            resolved.encodedPath.startsWith("/login")
        ) {
            return true
        }
        val unwrapped = fromVpnUrl(resolved) ?: resolved
        if (unwrapped.host.equals(SID_PORTAL_HOST, ignoreCase = true) &&
            unwrapped.encodedPath.startsWith("/login")
        ) {
            val service = unwrapped.queryParameter("service").orEmpty()
            val target = service.toHttpUrlOrNull()
            return service.isEmpty() || (target != null && target.host == VPN_HOST && fromVpnUrl(target) == null)
        }
        return false
    }

    /**
     * 校外直连校内域时，校园防火墙可能直接返回 HTTP 403/451/502/503（如校园卡“请使用 VPN”页面）
     * 或 HTTP 200 的校内访问提示页，而非 TCP 超时/拒绝。命中时视为直连受限，立即降级走 WebVPN。
     */
    fun isDirectCampusBlock(response: Response): Boolean {
        val code = response.code
        val contentType = response.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
        if (code in 300..399 && response.header("Location")?.let { response.request.url.resolve(it)?.host } == VPN_HOST) return true
        if (code in setOf(403, 451, 502, 503, 504)) {
            if (contentType.contains("json")) {
                val preview = runCatching { response.peekBody(2048).string().trim() }.getOrDefault("")
                if (preview.startsWith("{")) return false
            }
            return true
        }
        if (code == 200 && contentType.contains("html")) {
            val lower = runCatching { response.peekBody(8192).string() }
                .getOrDefault("")
                .lowercase(Locale.ROOT)
            if (lower.isEmpty()) return false
            val businessMarkers = listOf(
                "一卡通查询平台",
                "raspublickey",
                "研究生管理信息系统",
                "graduate management",
                "login-page-flowkey"
            )
            if (businessMarkers.any { lower.contains(it) }) return false
            val blockMarkers = listOf(
                "请使用vpn",
                "请使用 vpn",
                "请连接vpn",
                "请连接校园网",
                "仅限校内",
                "w.buct.edu.cn"
            )
            return blockMarkers.any { lower.contains(it) }
        }
        return false
    }

    /** 只补齐 Wengine 客户端标识，不改动当前已激活的票。 */
    fun ensureZteCid() {
        if (zteCid.isNotBlank()) return
        runCatching { fetchInitialVpnTicket() }
    }

    fun ensureTicket(forceRefresh: Boolean = false, forceFreshSid: Boolean = false): String? {
        synchronized(ticketLock) {
            checkOwner()
            val expectedOwner = ticketOwner
            val now = SystemClock.elapsedRealtime()
            if (!forceRefresh && cachedTicket.isNotBlank() && now - ticketFetchedAtMs < TICKET_SOFT_TTL_MS) {
                return cachedTicket
            }
            if (!forceRefresh && cachedTicket.isBlank()) {
                val persisted = readVpnTicketFn?.invoke().orEmpty().trim()
                if (persisted.isNotBlank()) {
                    cachedTicket = persisted
                    ticketFetchedAtMs = now
                    return persisted
                }
            }
            if (forceRefresh) {
                cachedTicket = ""
                saveVpnTicketFn?.invoke("")
                ticketFetchedAtMs = 0L
            }
            lastFailureReason = ""

            return try {
                var vpnTicket = fetchInitialVpnTicket() ?: return null
                val casTicket = fetchCasTicketForVpn(forceFreshSid) ?: return null
                com.buct.course.util.DiagLog.i(
                    "WebVpn",
                    "ticket init=${vpnTicket.length} cas=${casTicket.length}"
                )
                vpnTicket = activateVpnTicket(vpnTicket, casTicket) ?: return null
                com.buct.course.util.DiagLog.i("WebVpn", "ticket active=${vpnTicket.length}")
                if (owner() != expectedOwner) return null
                cachedTicket = vpnTicket
                ticketFetchedAtMs = SystemClock.elapsedRealtime()
                lastFailureReason = ""
                saveVpnTicketFn?.invoke(vpnTicket)
                vpnTicket
            } catch (e: IOException) {
                if (lastFailureReason.isBlank()) {
                    lastFailureReason = "net-${e.javaClass.simpleName}"
                }
                null
            }
        }
    }

    fun activateWithCasTicket(casTicket: String): String? {
        val cleanCas = casTicket.trim()
        if (cleanCas.isEmpty()) return null
        synchronized(ticketLock) {
            lastFailureReason = ""
            return try {
                val initTicket = fetchInitialVpnTicket() ?: return null
                val activeTicket = activateVpnTicket(initTicket, cleanCas) ?: return null
                cachedTicket = activeTicket
                ticketFetchedAtMs = SystemClock.elapsedRealtime()
                lastReloginFailureMs = 0L
                lastReloginFailureReason = ""
                lastFailureReason = ""
                saveVpnTicketFn?.invoke(activeTicket)
                activeTicket
            } catch (e: IOException) {
                if (lastFailureReason.isBlank()) {
                    lastFailureReason = "net-${e.javaClass.simpleName}"
                }
                null
            }
        }
    }

    internal fun updateTicketFromResponse(response: Response, expected: String? = null) {
        if (response.request.url.host != VPN_HOST || !response.request.url.isHttps) return
        synchronized(ticketLock) {
            if (ticketOwner != owner() || expected != null && expected != cachedTicket) return
            captureZteCid(response.headers("Set-Cookie"))
            val rotated = extractCookieValue(response.headers("Set-Cookie"), VPN_COOKIE_NAME)
            if (rotated.isNotBlank() && rotated != cachedTicket && !rotated.equals("deleteMe", true)) {
                cachedTicket = rotated
                ticketFetchedAtMs = SystemClock.elapsedRealtime()
                saveVpnTicketFn?.invoke(rotated)
            }
        }
    }

    internal fun mergeTicketCookie(existingHeader: String?, ticket: String): String {
        val parts = ArrayList<String>()
        parts += "$VPN_COOKIE_NAME=$ticket"
        if (!existingHeader.isNullOrBlank()) {
            for (segment in existingHeader.split(';')) {
                val trimmed = segment.trim()
                if (trimmed.isEmpty()) continue
                val eq = trimmed.indexOf('=')
                val name = if (eq > 0) trimmed.substring(0, eq).trim() else trimmed
                if (!name.equals(VPN_COOKIE_NAME, ignoreCase = true)) {
                    parts += trimmed
                }
            }
        }
        return parts.joinToString("; ")
    }

    /** 网关请求的 Cookie：票 + Wengine 客户端标识，保持调用方原有 Cookie。 */
    internal fun vpnCookieHeader(existingHeader: String?, ticket: String): String {
        val base = mergeTicketCookie(existingHeader, ticket)
        val cid = zteCid.trim()
        if (cid.isBlank()) return base
        val names = base.split(';').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq > 0) part.substring(0, eq).trim() else null
        }
        if (names.any { it.equals("_zte_cid_", ignoreCase = true) }) return base
        return "$base; _zte_cid_=$cid"
    }

    internal fun captureZteCid(setCookieHeaders: List<String>) {
        val cid = extractCookieValue(setCookieHeaders, "_zte_cid_")
        if (cid.isNotBlank()) zteCid = cid
        val refresh = extractCookieValue(setCookieHeaders, "refresh")
        if (refresh.isNotBlank()) refreshCookie = refresh
    }

    /** 浏览器 WebView 完成 sidadapter 握手后交回的网关票与客户端标识。 */
    fun adoptBrowserSession(ticket: String, rawCookies: String) {
        if (ticket.isBlank()) return
        synchronized(ticketLock) {
            checkOwner()
            cachedTicket = ticket
            ticketFetchedAtMs = SystemClock.elapsedRealtime()
            refreshCookie = "0"
            lastFailureReason = ""
            adoptZteCid(rawCookies)
            saveVpnTicketFn?.invoke(ticket)
            com.buct.course.util.DiagLog.i(
                "WebVpn",
                "browser adopt ticket=${ticket.length} cookies=${cookieKeysSummary(rawCookies)}"
            )
        }
    }

    /** 复用统一认证会话里的 `_zte_cid_`，否则网关会把财务请求当成另一个客户端。 */
    fun adoptZteCid(rawCookies: String) {
        if (rawCookies.isBlank()) return
        for (segment in rawCookies.split(';')) {
            val pair = segment.trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            if (pair.substring(0, eq).trim().equals("_zte_cid_", ignoreCase = true)) {
                val value = pair.substring(eq + 1).trim()
                if (value.isNotBlank()) {
                    zteCid = value
                    com.buct.course.util.DiagLog.i(
                        "WebVpn",
                        "zte adopt len=${value.length}"
                    )
                }
                return
            }
        }
    }

    private fun cookieKeysSummary(rawCookies: String): String {
        if (rawCookies.isBlank()) return "none"
        val keys = rawCookies.split(';')
            .mapNotNull { seg ->
                val eq = seg.indexOf('=')
                if (eq > 0) seg.substring(0, eq).trim().takeIf { it.isNotEmpty() } else null
            }
            .distinct()
        return if (keys.isEmpty()) "none" else keys.joinToString(",")
    }

    private fun fetchInitialVpnTicket(): String? {
        val req = Request.Builder()
            // 浏览器从受保护地址进入时，网关先走 /login?cas_login=true 建立 CAS 登录流；
            // 只用 /login 拿到的票没有待验证的 CAS 上下文，后续 token-login 会落到 failed。
            .url("$VPN_BASE/login?cas_login=true")
            .header("User-Agent", SID_PORTAL_UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .get()
            .build()
        return vpnHttpClient.newCall(req).execute().use { resp ->
            captureZteCid(resp.headers("Set-Cookie"))
            val ticket = extractCookieValue(resp.headers("Set-Cookie"), VPN_COOKIE_NAME)
            if (ticket.isBlank()) {
                lastFailureReason = "init-http-${resp.code}-no-cookie"
                null
            } else {
                ticket
            }
        }
    }

    private fun fetchCasTicketForVpn(forceFresh: Boolean = false): String? {
        // Wengine 的 CAS 回调地址必须带 cas_login=true，否则网关不认这张 ST。
        val casService = "$VPN_BASE/login?cas_login=true"
        val casLoginUrl = "$SID_PORTAL_BASE/login?service=${URLEncoder.encode(casService, "UTF-8")}"
        val jar = MatchingMemoryCookieJar()
        val rawSidCookies = readSidCookiesFn?.invoke().orEmpty().trim()
        val keyInfo = cookieKeysSummary(rawSidCookies)
        if (!forceFresh && rawSidCookies.isNotBlank()) {
            jar.seed(rawSidCookies, SID_PORTAL_HOST)
        }
        val sidClient = vpnHttpClient.newBuilder().cookieJar(jar).build()

        var entryHtml = ""
        var probeReason = ""
        if (!forceFresh && rawSidCookies.isNotBlank()) {
            val probe = followCasToVpnTicket(sidClient, casLoginUrl)
            if (probe.ticket != null) {
                val refreshed = exportSidCookieHeader(jar)
                if (refreshed.isNotBlank() && refreshed != rawSidCookies) {
                    saveSidCookiesIfAuthenticated(refreshed)
                }
                return probe.ticket
            }
            entryHtml = probe.html
            probeReason = probe.reason
        }

        val now = SystemClock.elapsedRealtime()
        if (lastReloginFailureMs > 0L && now - lastReloginFailureMs < RELOGIN_FAILURE_COOLDOWN_MS) {
            val prevRelogin = lastReloginFailureReason.ifBlank { "unknown" }
            lastFailureReason = if (probeReason.isNotBlank()) {
                "$probeReason(keys=$keyInfo),cooldown($prevRelogin)"
            } else {
                "cooldown($prevRelogin,keys=$keyInfo)"
            }
            return null
        }

        val creds = readSavedCredentialsFn?.invoke()
        if (creds == null) {
            lastFailureReason = when {
                rawSidCookies.isBlank() -> "sid-empty,no-creds"
                probeReason.isNotBlank() -> "$probeReason(keys=$keyInfo),no-creds"
                else -> "cas-probe-fail(keys=$keyInfo),no-creds"
            }
            return null
        }
        val username = creds.first.trim()
        val passwordChars = creds.second
        if (username.isEmpty() || passwordChars.isEmpty()) {
            passwordChars.fill('\u0000')
            lastFailureReason = "empty-creds(keys=$keyInfo)"
            return null
        }

        return try {
            if (entryHtml.isBlank()) {
                val probe = followCasToVpnTicket(sidClient, casLoginUrl)
                if (probe.ticket != null) {
                    val refreshed = exportSidCookieHeader(jar)
                    saveSidCookiesIfAuthenticated(refreshed)
                    lastReloginFailureMs = 0L
                    lastReloginFailureReason = ""
                    return probe.ticket
                }
                entryHtml = probe.html
                probeReason = probe.reason
            }
            if (entryHtml.isBlank()) {
                recordReloginFailure(probeReason.ifBlank { "cas-entry-empty(keys=$keyInfo)" })
                return null
            }

            var doc = Jsoup.parse(entryHtml)
            var execution = doc.selectFirst("#login-page-flowkey")?.text()?.trim().orEmpty()
            var croypto = doc.selectFirst("#login-croypto")?.text()?.trim().orEmpty()
            var errorCode = doc.selectFirst("#login-error-msg")?.text()?.trim().orEmpty()
                .ifEmpty { doc.selectFirst("#login-error-code")?.text()?.trim().orEmpty() }
            var second = doc.selectFirst("#sso-second")?.text()?.trim().orEmpty()

            if (!forceFresh && rawSidCookies.isNotBlank() && errorCode.isEmpty() && (execution.isEmpty() || croypto.isEmpty())) {
                jar.clear()
                val cleanProbe = followCasToVpnTicket(sidClient, casLoginUrl)
                if (cleanProbe.ticket != null) {
                    val refreshed = exportSidCookieHeader(jar)
                    saveSidCookiesIfAuthenticated(refreshed)
                    lastReloginFailureMs = 0L
                    lastReloginFailureReason = ""
                    return cleanProbe.ticket
                }
                if (cleanProbe.html.isNotBlank()) {
                    entryHtml = cleanProbe.html
                    doc = Jsoup.parse(entryHtml)
                    execution = doc.selectFirst("#login-page-flowkey")?.text()?.trim().orEmpty()
                    croypto = doc.selectFirst("#login-croypto")?.text()?.trim().orEmpty()
                    errorCode = doc.selectFirst("#login-error-msg")?.text()?.trim().orEmpty()
                        .ifEmpty { doc.selectFirst("#login-error-code")?.text()?.trim().orEmpty() }
                    second = doc.selectFirst("#sso-second")?.text()?.trim().orEmpty()
                }
            }

            if (errorCode.isNotEmpty()) {
                recordReloginFailure("relogin-err($errorCode)")
                return null
            }
            if (second.isNotEmpty()) {
                recordReloginFailure("relogin-2fa")
                return null
            }
            if (execution.isEmpty() || croypto.isEmpty()) {
                recordReloginFailure("relogin-no-params(len=${entryHtml.length})")
                return null
            }

            val encPwd = BuctAesCrypto.encrypt(croypto, String(passwordChars))
            val encCaptcha = BuctAesCrypto.encrypt(croypto, "{}")

            val form = FormBody.Builder()
                .add("type", "UsernamePassword")
                .add("_eventId", "submit")
                .add("username", username)
                .add("password", encPwd)
                .add("croypto", croypto)
                .add("execution", execution)
                .add("captcha_code", "")
                .add("captcha_payload", encCaptcha)
                .add("geolocation", "")
                .build()

            val postReq = Request.Builder()
                .url(casLoginUrl)
                .header("User-Agent", SID_PORTAL_UA)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Origin", SID_PORTAL_BASE)
                .header("Referer", casLoginUrl)
                .post(form)
                .build()

            var postFailReason = ""
            val nextUrl = sidClient.newCall(postReq).execute().use { resp ->
                if (resp.code !in 300..399) {
                    val postBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                    val postDoc = if (postBody.isNotBlank()) Jsoup.parse(postBody) else null
                    val postErr = postDoc?.let { d ->
                        d.selectFirst("#login-error-msg")?.text()?.trim().orEmpty()
                            .ifEmpty { d.selectFirst("#login-error-code")?.text()?.trim().orEmpty() }
                    }.orEmpty()
                    val postSecond = postDoc?.selectFirst("#sso-second")?.text()?.trim().orEmpty()
                    postFailReason = buildString {
                        append("relogin-post-http${resp.code}")
                        if (postSecond.isNotEmpty()) append("-2fa")
                        else if (postErr.isNotEmpty()) append("-err($postErr)")
                    }
                    null
                } else {
                    val loc = resp.header("Location").orEmpty()
                    if (loc.isNotBlank()) resp.request.url.resolve(loc)?.toString() ?: loc
                    else {
                        postFailReason = "relogin-3xx-no-loc"
                        null
                    }
                }
            }
            if (nextUrl.isNullOrBlank()) {
                recordReloginFailure(postFailReason.ifBlank { "relogin-post-empty" })
                return null
            }

            val resolvedUrl = nextUrl.toHttpUrlOrNull()
            val directTicket = resolvedUrl?.let(::extractTicketIfVpnCallback)
            val followResult = if (directTicket == null) followCasToVpnTicket(sidClient, nextUrl) else null
            val ticket = directTicket ?: followResult?.ticket
            if (ticket.isNullOrBlank()) {
                recordReloginFailure(followResult?.reason?.ifBlank { "relogin-no-ticket" } ?: "relogin-no-ticket")
                return null
            }

            lastReloginFailureMs = 0L
            lastReloginFailureReason = ""
            val exported = exportSidCookieHeader(jar)
            saveSidCookiesIfAuthenticated(exported)
            ticket
        } catch (e: Exception) {
            recordReloginFailure("relogin-exc-${e.javaClass.simpleName}")
            null
        } finally {
            passwordChars.fill('\u0000')
        }
    }

    private fun recordReloginFailure(reason: String) {
        lastReloginFailureMs = SystemClock.elapsedRealtime()
        lastReloginFailureReason = reason
        lastFailureReason = reason
    }

    private data class CasProbeResult(val ticket: String?, val html: String = "", val reason: String = "")

    private fun followCasToVpnTicket(sidClient: OkHttpClient, startUrl: String): CasProbeResult {
        var current = startUrl.toHttpUrlOrNull() ?: return CasProbeResult(null, "", "cas-bad-url")
        extractTicketIfVpnCallback(current)?.let { return CasProbeResult(it) }

        var hops = 0
        while (hops < 6) {
            hops++
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", SID_PORTAL_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .get()
                .build()

            var statusReason = ""
            val outcome = sidClient.newCall(req).execute().use { resp ->
                when {
                    resp.code in 300..399 -> {
                        val loc = resp.header("Location").orEmpty()
                        val resolved = if (loc.isNotBlank()) current.resolve(loc) else null
                        if (resolved == null) statusReason = "cas-3xx-bad-loc"
                        resolved to ""
                    }
                    resp.isSuccessful -> {
                        val html = resp.body?.string().orEmpty()
                        val fk = if (html.contains("login-page-flowkey")) 1 else 0
                        val err = if (html.isNotBlank()) {
                            runCatching {
                                val d = Jsoup.parse(html)
                                d.selectFirst("#login-error-msg")?.text()?.trim().orEmpty()
                                    .ifEmpty { d.selectFirst("#login-error-code")?.text()?.trim().orEmpty() }
                            }.getOrDefault("")
                        } else ""
                        statusReason = buildString {
                            append("cas-http${resp.code}(fk=$fk")
                            if (err.isNotEmpty()) append(",err=$err")
                            append(")")
                        }
                        null to html
                    }
                    else -> {
                        statusReason = "cas-http${resp.code}"
                        null to ""
                    }
                }
            }
            val nextUrl = outcome.first
            if (nextUrl == null) {
                return CasProbeResult(null, outcome.second, statusReason)
            }
            com.buct.course.util.DiagLog.i(
                "WebVpn",
                "cas-hop host=${current.host}${current.encodedPath.take(50)} -> " +
                    "${nextUrl.host}${nextUrl.encodedPath.take(50)}"
            )
            extractTicketIfVpnCallback(nextUrl)?.let { ticket ->
                com.buct.course.util.DiagLog.i(
                    "WebVpn",
                    "cas-ticket issuer=${current.host}${current.encodedPath.take(70)} " +
                        "callback=${nextUrl.host}${nextUrl.encodedPath.take(40)} len=${ticket.length}"
                )
                return CasProbeResult(ticket)
            }
            val host = nextUrl.host.lowercase(Locale.ROOT)
            if (host != SID_PORTAL_HOST && host != "portal.buct.edu.cn") {
                return CasProbeResult(null, "", "cas-redir-$host")
            }
            current = nextUrl
        }
        return CasProbeResult(null, "", "cas-max-hops")
    }

    private fun extractTicketIfVpnCallback(url: HttpUrl): String? {
        if (!url.host.equals(VPN_HOST, ignoreCase = true)) return null
        return url.queryParameter("ticket")?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun activateVpnTicket(initialVpnTicket: String, casTicket: String): String? {
        var ticket = initialVpnTicket
        var currentUrl = "$VPN_BASE/login?cas_login=true" +
            "&ticket=${URLEncoder.encode(casTicket, "UTF-8")}"
        for (hop in 0 until 5) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", SID_PORTAL_UA)
                .header(
                    "Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
                )
                .header("Cookie", vpnCookieHeader(null, ticket))
                .get()
                .build()
            val outcome = vpnHttpClient.newCall(req).execute().use { resp ->
                val rotated = extractCookieValue(resp.headers("Set-Cookie"), VPN_COOKIE_NAME)
                if (rotated.isNotBlank()) ticket = rotated
                captureZteCid(resp.headers("Set-Cookie"))
                val loc = resp.header("Location").orEmpty()
                com.buct.course.util.DiagLog.i(
                    "WebVpn",
                    "activate#$hop HTTP ${resp.code}"
                )
                when {
                    resp.code in 300..399 -> {
                        val next = resp.request.url.resolve(loc)
                        when {
                            next == null -> "fail"
                            !next.isHttps || next.host != VPN_HOST -> "fail"
                            next.encodedPath.startsWith("/wengine-vpn") -> {
                                currentUrl = next.toString()
                                "continue"
                            }
                            next.encodedPath.startsWith("/login") -> "fail"
                            else -> "ok"
                        }
                    }
                    !resp.isSuccessful -> "fail"
                    else -> {
                        val body = resp.body?.string().orEmpty()
                        if (body.contains("login-page-flowkey")) "fail" else "ok"
                    }
                }
            }
            when (outcome) {
                "ok" -> return ticket
                "fail" -> {
                    lastFailureReason = "activate-$hop-rejected"
                    return null
                }
            }
        }
        lastFailureReason = "activate-max-hops"
        return null
    }

    private fun exportSidCookieHeader(jar: MatchingMemoryCookieJar): String {
        val probeUrl = "$SID_PORTAL_BASE/login".toHttpUrl()
        val merged = LinkedHashMap<String, String>()
        jar.loadForRequest(probeUrl).forEach { cookie ->
            merged[cookie.name] = cookie.value
        }
        jar.cookiesSetBy(SID_PORTAL_HOST, 443).forEach { cookie ->
            if (!merged.containsKey(cookie.name) && cookie.value.isNotBlank()) {
                merged[cookie.name] = cookie.value
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun extractCookieValue(setCookieHeaders: List<String>, targetName: String): String {
        var latest = ""
        for (header in setCookieHeaders) {
            val pair = header.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            if (name.equals(targetName, ignoreCase = true)) {
                val value = pair.substring(eq + 1).trim()
                if (value.isNotBlank() && !value.equals("deleteMe", ignoreCase = true)) {
                    latest = value
                }
            }
        }
        return latest
    }

    private fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hexChars = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hexChars[v ushr 4]
            chars[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(chars)
    }

    private fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = hexDigit(hex[i * 2])
            val lo = hexDigit(hex[i * 2 + 1])
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }
}

/**
 * 校内域 OkHttp 应用层拦截器：直连优先（3s 快速连接超时），失败后自动降级走 WebVPN（w.buct.edu.cn）。
 */
private class VpnRoute(val ticket: String, val cookie: String, val owner: String) {
    var responseCookies: List<String> = emptyList()
}

private class BuctWebVpnInterceptor(private val jar: okhttp3.CookieJar) : Interceptor {
    companion object {
        private const val DIRECT_CONNECT_TIMEOUT_MS = 3_000
        private const val DIRECT_PROBE_READ_MS = 4_000
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalReq = chain.request()
        if (!BuctWebVpn.isCampusOnlyUrl(originalReq.url)) {
            return chain.proceed(originalReq)
        }
        val host = originalReq.url.host
        val owner = BuctWebVpn.owner()
        val network = BuctWebVpn.network()
        val gatewayOnly = BuctWebVpn.isNetworkSelfService(originalReq.url)
        val route = if (gatewayOnly) CampusRoutes.Path.VPN else BuctWebVpn.route(host, network)
        val replayable = originalReq.tag(NoVpnReplay::class.java) == null &&
            originalReq.body?.let { !it.isOneShot() && !it.isDuplex() } != false

        fun remember(path: CampusRoutes.Path) {
            if (owner == BuctWebVpn.owner()) BuctWebVpn.rememberRoute(host, network, path)
        }

        fun direct(): Response {
            val connect = chain.connectTimeoutMillis().takeIf { it > 0 } ?: DIRECT_CONNECT_TIMEOUT_MS
            var probe = chain.withConnectTimeout(minOf(connect, DIRECT_CONNECT_TIMEOUT_MS), TimeUnit.MILLISECONDS)
            // 部分校外网络接收 TCP 后一直不响应 TLS。只缩短首次只读探路，不影响已可用的业务请求。
            if (route != CampusRoutes.Path.DIRECT && originalReq.method == "GET" && replayable &&
                originalReq.url.queryParameter("ticket") == null) {
                val read = chain.readTimeoutMillis().takeIf { it > 0 } ?: DIRECT_PROBE_READ_MS
                probe = probe.withReadTimeout(minOf(read, DIRECT_PROBE_READ_MS), TimeUnit.MILLISECONDS)
            }
            return probe.proceed(originalReq)
        }

        var directAttempted = false
        var directError: IOException? = null

        if (route != CampusRoutes.Path.VPN) {
            directAttempted = true
            try {
                val resp = direct()
                if (replayable && BuctWebVpn.isDirectCampusBlock(resp)) {
                    resp.close()
                    remember(CampusRoutes.Path.VPN)
                } else {
                    remember(CampusRoutes.Path.DIRECT)
                    return resp
                }
            } catch (e: IOException) {
                if (!replayable || chain.call().isCanceled() || !BuctWebVpn.isDirectNetworkFailure(e)) {
                    throw e
                }
                directError = e
                remember(CampusRoutes.Path.VPN)
            }
        }

        if (owner != BuctWebVpn.owner() || chain.call().isCanceled()) throw IOException("请求已取消或账号已切换")
        val ticket = BuctWebVpn.ensureTicket(forceRefresh = false)
        if (owner != BuctWebVpn.owner() || chain.call().isCanceled()) throw IOException("请求已取消或账号已切换")
        if (ticket.isNullOrBlank()) {
            if (!directAttempted && !gatewayOnly) {
                remember(CampusRoutes.Path.PROBE)
                try {
                    val resp = direct()
                    if (BuctWebVpn.isDirectCampusBlock(resp)) {
                        resp.close()
                        remember(CampusRoutes.Path.VPN)
                        throw authRequiredException(
                            "校外访问校内系统需要通过 WebVPN，请先登录统一身份认证或切换至校园网"
                        )
                    }
                    remember(CampusRoutes.Path.DIRECT)
                    return resp
                } catch (e: IOException) {
                    if (e is BuctWebVpnAuthRequiredException) throw e
                    if (BuctWebVpn.isDirectNetworkFailure(e)) {
                        remember(CampusRoutes.Path.VPN)
                        throw authRequiredException(
                            "校外访问校内系统需要通过 WebVPN，请先登录统一身份认证或切换至校园网",
                            e
                        )
                    }
                    throw e
                }
            }
            throw authRequiredException(
                "校外访问校内系统需要通过 WebVPN，请先登录统一身份认证或切换至校园网",
                directError
            )
        }

        val vpnReq = buildVpnRequest(originalReq, ticket, owner)
        val resp = try {
            chain.proceed(vpnReq)
        } catch (e: IOException) {
            if (!directAttempted && replayable && !chain.call().isCanceled() && BuctWebVpn.isDirectNetworkFailure(e)) {
                // 留到下一次独立查询重试直连，不在一次性 CAS 回调中跨通道重放请求。
                remember(CampusRoutes.Path.PROBE)
            }
            throw e
        }

        if (!BuctWebVpn.isVpnLoginRedirect(resp)) {
            val normalized = normalizeVpnResponse(resp, originalReq)
            if (normalized.code in 200..399) remember(CampusRoutes.Path.VPN)
            return normalized
        }

        com.buct.course.util.DiagLog.i(
            "WebVpn",
            "auth-redirect " + originalReq.url.host
        )
        resp.close()
        if (!replayable || owner != BuctWebVpn.owner() || chain.call().isCanceled()) {
            throw authRequiredException(
                "WebVPN 统一身份认证会话已失效，请重新登录统一身份认证"
            )
        }

        val refreshedTicket = BuctWebVpn.renewRejected(ticket)
        if (refreshedTicket.isNullOrBlank()) {
            throw authRequiredException(
                "WebVPN 统一身份认证会话已失效，请重新登录统一身份认证"
            )
        }

        if (chain.call().isCanceled()) throw IOException("请求已取消")
        val retryReq = buildVpnRequest(originalReq, refreshedTicket, owner)
        val retryResp = chain.proceed(retryReq)
        if (BuctWebVpn.isVpnLoginRedirect(retryResp)) {
            retryResp.close()
            throw authRequiredException(
                "WebVPN 统一身份认证会话已失效，请重新登录统一身份认证"
            )
        }
        val normalized = normalizeVpnResponse(retryResp, originalReq)
        if (normalized.code in 200..399) remember(CampusRoutes.Path.VPN)
        return normalized
    }

    private fun authRequiredException(prefix: String, cause: Throwable? = null): BuctWebVpnAuthRequiredException {
        val reason = BuctWebVpn.lastFailureReason
        val msg = if (reason.isNotBlank()) "$prefix（原因：$reason）" else prefix
        return BuctWebVpnAuthRequiredException(msg, cause)
    }

    private fun buildVpnRequest(originalReq: Request, ticket: String, owner: String): Request {
        if (owner != BuctWebVpn.owner()) throw IOException("账号已切换")
        val cookies = linkedMapOf<String, String>()
        jar.loadForRequest(originalReq.url).forEach { cookies.putIfAbsent(it.name, it.value) }
        originalReq.header("Cookie").orEmpty().split(';').forEach { part ->
            if ('=' in part) cookies[part.substringBefore('=').trim()] = part.substringAfter('=').trim()
        }
        val business = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val builder = originalReq.newBuilder()
            .url(BuctWebVpn.toVpnUrl(originalReq.url))
            .removeHeader("Host")
            .removeHeader("Cookie")
            .tag(VpnRoute::class.java, VpnRoute(ticket, business, owner))

        if (originalReq.header("Origin") != null) {
            builder.header("Origin", BuctWebVpn.VPN_BASE)
        }
        originalReq.header("Referer")?.toHttpUrlOrNull()?.let { ref ->
            val refHost = ref.host.lowercase(Locale.ROOT)
            if (refHost == "buct.edu.cn" || refHost.endsWith(".buct.edu.cn")) {
                builder.header("Referer", BuctWebVpn.toVpnUrl(ref).toString())
            }
        }
        return builder.build()
    }

    private fun normalizeVpnResponse(resp: Response, originalReq: Request): Response {
        val builder = resp.newBuilder()
            .request(originalReq)
            .header(BuctWebVpn.HEADER_VIA_WEBVPN, "1")
        if (resp.code in 300..399) {
            val loc = resp.header("Location")?.trim().orEmpty()
            if (loc.isNotEmpty()) {
                BuctWebVpn.businessLocation(originalReq.url, loc)?.let {
                    builder.header("Location", it.toString())
                }
            }
        }
        val route = resp.request.tag(VpnRoute::class.java)
        if (route == null || route.owner != BuctWebVpn.owner()) {
            resp.close()
            throw IOException("WebVPN 请求已失效")
        }
        val rawCookies = route.responseCookies
        rawCookies.forEach { builder.addHeader("Set-Cookie", it) }
        val businessCookies = rawCookies.mapNotNull {
            okhttp3.Cookie.parse(originalReq.url, it)
        }
        if (businessCookies.isNotEmpty()) jar.saveFromResponse(originalReq.url, businessCookies)
        return builder.build()
    }
}

/**
 * 网络层 Cookie 兜底拦截器：在 OkHttp BridgeInterceptor 之后运行，防止客户端 CookieJar
 * （如 .buct.edu.cn 全局 Cookie 或旧缓存）覆盖当前请求的 WebVPN 票据，同时剥离内部传递头。
 */
private class BuctWebVpnNetworkInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val route = req.tag(VpnRoute::class.java) ?: return chain.proceed(req)
        if (req.url.host != BuctWebVpn.VPN_HOST || !req.url.isHttps || route.owner != BuctWebVpn.owner())
            throw IOException("WebVPN 请求目标或账号已变更")
        // BridgeInterceptor 已经运行。只用原业务域的 Cookie，避免把其他子系统的会话带进来。
        val cleanReq = req.newBuilder()
            .header("Cookie", BuctWebVpn.vpnCookieHeader(route.cookie, route.ticket))
            .build()
        val resp = chain.proceed(cleanReq)
        if (route.owner != BuctWebVpn.owner()) {
            resp.close()
            throw IOException("账号已切换")
        }
        val business = mutableListOf<String>()
        for (raw in resp.headers("Set-Cookie")) {
            if (raw.substringBefore('=').trim().lowercase() in BuctWebVpn.gatewayOnlyCookies) continue
            business += raw.replace(Regex("""(?i);\s*domain=\.?w\.buct\.edu\.cn(?=;|$)"""), "")
        }
        // 网关域不能保存业务 Cookie，交给应用层按原主机写回。
        val builder = resp.newBuilder().removeHeader("Set-Cookie")
        if (!BuctWebVpn.isVpnLoginRedirect(resp)) BuctWebVpn.updateTicketFromResponse(resp, route.ticket)
        route.responseCookies = business
        return builder.build()
    }
}
