package com.buct.course.portal

import com.buct.course.login.BuctWebVpn
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 校园网在线信息（来自 rad_user_info，基于当前 IP）。 */
data class CampusNetInfo(
    val userName: String,
    val realName: String,
    /** 账户余额（元） */
    val balanceYuan: Double,
    /** 电子钱包余额（元） */
    val walletYuan: Double,
    val productName: String,
    /** 本月已用流量（字节） */
    val usedBytes: Long,
    /** 剩余流量（字节） */
    val remainBytes: Long,
    val onlineDevices: Int,
    val onlineIp: String,
    /** error == ok 表示当前在线 */
    val online: Boolean
)

/** 一条缴费记录。 */
data class CampusNetPayment(
    val time: String,
    val amountYuan: Double,
    val method: String
)

/** 一条月度结算。 */
data class CampusNetSettlement(
    val month: String,
    val feeYuan: Double,
    val trafficText: String,
    val durationText: String
)

/**
 * 校园网网费（深澜 SRun v5.0.2）。
 *
 * - `rad_user_info`：基于当前 IP，不需要登录；校外会返回 error != ok。
 * - `:8800` 自服务：免密 SSO `?data=Base64("zh-CN:学号")`，需要 PHPSESSID_8800。
 * - 校园网内可直连；校外需要 WebVPN（`:8800` 的 https-8800 改写未验证）。
 */
object CampusNetClient {

    private const val RAD_URL = "https://tree.buct.edu.cn/cgi-bin/rad_user_info"
    private const val SSO_URL = "http://tree.buct.edu.cn:8800/site/sso"
    private const val HOME_URL = "http://tree.buct.edu.cn:8800/home"
    private const val PAY_URL = "http://tree.buct.edu.cn:8800/log/pay"
    private const val SETTLE_URL = "http://tree.buct.edu.cn:8800/log/check-out"

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"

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
    }

    private val client: OkHttpClient by lazy {
        BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .cookieJar(cookieJar)
                .followRedirects(true)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        )
    }

    @Volatile private var loggedIn = false

    fun hasSession(): Boolean = loggedIn

    /** 退出登录时由 [com.buct.course.portal.PortalSsoManager.clearAll] 调用。 */
    fun clearSession() {
        cookieJar.clear()
        loggedIn = false
    }

    /**
     * 免密登录自服务。
     *
     * `data` 是 `Base64("zh-CN:学号")`，服务端校验后种下 `PHPSESSID_8800`。
     */
    fun login(userId: String): Boolean {
        val clean = userId.trim()
        if (clean.isBlank()) return false
        cookieJar.clear()
        loggedIn = false
        val payload = android.util.Base64.encodeToString(
            "zh-CN:$clean".toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )
        val url = "$SSO_URL?data=${URLEncoder.encode(payload, "UTF-8")}"
        return runCatching {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", UA).get().build()
            ).execute().use { resp ->
                // 成功后 302 到 /home
                resp.isSuccessful || resp.code in 300..399
            }
        }.getOrDefault(false).also { loggedIn = it }
    }

    /** 在线信息（基于当前 IP，不依赖登录）。 */
    fun fetchInfo(): CampusNetInfo? {
        val url = "$RAD_URL?callback=cb&_=${System.currentTimeMillis()}"
        BuctWebVpn.clearPreferVpn("tree.buct.edu.cn")
        return runCatching {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", UA).get().build()
            ).execute().use { resp ->
                // rad_user_info 按客户端 IP 返回；走 WebVPN 后 IP 变成网关出口，
                // 拿到的是共享出口的数据，不是本人流量，宁可返回空。
                if (resp.header(BuctWebVpn.HEADER_VIA_WEBVPN) == "1") return null
                val text = resp.body?.string().orEmpty()
                val json = extractJsonp(text) ?: return null
                val root = JSONObject(json)
                CampusNetInfo(
                    userName = root.optString("user_name", ""),
                    realName = root.optString("real_name", ""),
                    balanceYuan = root.optDouble("user_balance", 0.0),
                    walletYuan = root.optDouble("wallet_balance", 0.0),
                    productName = root.optString("products_name", ""),
                    usedBytes = root.optLong("sum_bytes", 0),
                    remainBytes = root.optLong("remain_bytes", 0),
                    onlineDevices = root.optInt("online_device_total", 0),
                    onlineIp = root.optString("online_ip", ""),
                    online = root.optString("error", "") == "ok"
                )
            }
        }.getOrNull()
    }

    /** 缴费清单。 */
    fun fetchPayments(): List<CampusNetPayment> {
        val html = fetchHtml(PAY_URL) ?: return emptyList()
        val out = ArrayList<CampusNetPayment>()
        // 表格行：学号 金额 方式 时间
        val rowRegex = Regex(
            """<tr[^>]*>\s*<td[^>]*>(\d{10})</td>\s*<td[^>]*>([\d.]+)</td>\s*<td[^>]*>([^<]+)</td>\s*<td[^>]*>([^<]+)</td>""",
            RegexOption.IGNORE_CASE
        )
        for (m in rowRegex.findAll(html)) {
            out += CampusNetPayment(
                time = m.groupValues[4].trim(),
                amountYuan = m.groupValues[2].toDoubleOrNull() ?: 0.0,
                method = m.groupValues[3].trim()
            )
        }
        return out
    }

    /** 月度结算。 */
    fun fetchSettlements(): List<CampusNetSettlement> {
        val html = fetchHtml(SETTLE_URL) ?: return emptyList()
        val out = ArrayList<CampusNetSettlement>()
        // 简化：抓「结算时间」与「实时费用」
        val rowRegex = Regex(
            """<tr[^>]*>.*?<td[^>]*>([\d.]+)</td>.*?<td[^>]*>([^<]*)</td>.*?<td[^>]*>(\d{4}-\d{2}-\d{2})""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (m in rowRegex.findAll(html)) {
            out += CampusNetSettlement(
                month = m.groupValues[3],
                feeYuan = m.groupValues[1].toDoubleOrNull() ?: 0.0,
                trafficText = m.groupValues[2].trim(),
                durationText = ""
            )
        }
        return out
    }

    // ---------------- 内部 ----------------

    private fun fetchHtml(url: String): String? {
        if (!loggedIn && !url.contains("rad_user_info")) return null
        return runCatching {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", UA).get().build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                decodeGbk(resp)
            }
        }.getOrNull()
    }

    private fun decodeGbk(resp: Response): String {
        val bytes = resp.body?.bytes() ?: return ""
        val ct = resp.header("Content-Type").orEmpty()
        return if (ct.contains("gbk", true) || ct.contains("gb2312", true)) {
            String(bytes, charset("GBK"))
        } else {
            String(bytes, Charsets.UTF_8)
        }
    }

    /** rad_user_info 是 JSONP：cb({...}) */
    private fun extractJsonp(text: String): String? {
        val start = text.indexOf('(')
        val end = text.lastIndexOf(')')
        if (start < 0 || end <= start) return null
        return text.substring(start + 1, end).trim().ifBlank { null }
    }
}
