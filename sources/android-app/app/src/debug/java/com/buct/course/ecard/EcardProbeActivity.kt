package com.buct.course.ecard

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.buct.course.login.BuctAesCrypto
import com.buct.course.login.BuctWebVpn
import com.buct.course.login.MatchingMemoryCookieJar
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 仅 debug 构建存在的校园卡链路探针。
 *
 * 用法：
 *   adb shell am start -n com.buct.course/.ecard.EcardProbeActivity \
 *     --es user 学号 --es pwd 统一认证密码 --es cardpwd 校园卡密码
 *
 * 它会依次执行：sidportal 密码登录 → 取 TGC → 注入 WebVPN → 换票 → 校园卡登录/余额/流水，
 * 每一步都打到 logcat（TAG=EcardProbe）。
 */
class EcardProbeActivity : Activity() {

    private companion object {
        const val TAG = "EcardProbe"
        const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/139.0.0.0 Mobile Safari/537.36"
        const val DEVICE_ID = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        const val SID_BASE = "https://sidportal.buct.edu.cn"
        const val JW_SERVICE = "https://jwglxt.buct.edu.cn/sso/jziotlogin"
        const val TAG_COOKIE = "Cookie"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = intent?.getStringExtra("user").orEmpty()
        val pwd = intent?.getStringExtra("pwd").orEmpty()
        val cardPwd = intent?.getStringExtra("cardpwd").orEmpty()
        if (user.isBlank() || pwd.isBlank()) {
            toast("缺少 user / pwd")
            finish()
            return
        }
        Thread {
            val ok = runCatching { probe(user, pwd, cardPwd) }.getOrElse {
                Log.e(TAG, "probe crashed: ${it.javaClass.simpleName}: ${it.message}", it)
                false
            }
            Log.i(TAG, "==== RESULT: ${if (ok) "SUCCESS" else "FAILED"} ====")
            runOnUiThread {
                toast(if (ok) "校园卡链路通，详见 logcat" else "失败，详见 logcat (TAG=EcardProbe)")
                finish()
            }
        }.start()
    }

    private fun probe(user: String, pwd: String, cardPwd: String): Boolean {
        val client = OkHttpClient.Builder()
            .cookieJar(MatchingMemoryCookieJar())
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

        // 1) 打开登录页，取 croypto / flowkey
        val service = URLEncoder.encode(JW_SERVICE, "UTF-8")
        val loginUrl = "$SID_BASE/login?service=$service"
        val page = client.newCall(
            Request.Builder().url(loginUrl).header("User-Agent", UA).header("Device-Id", DEVICE_ID).get().build()
        ).execute().use { resp ->
            Log.i(TAG, "1) login page: HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        val croypto = Regex("""id="login-croypto">([^<]*)<""").find(page)?.groupValues?.get(1)?.trim().orEmpty()
        val flowkey = Regex("""id="login-page-flowkey">([^<]*)<""").find(page)?.groupValues?.get(1)?.trim().orEmpty()
        Log.i(TAG, "2) croypto=${croypto.take(8)}… flowkey=${flowkey.take(16)}…")
        if (croypto.isBlank() || flowkey.isBlank()) return false

        val encPwd = runCatching { BuctAesCrypto.encrypt(croypto, pwd) }.getOrElse {
            Log.e(TAG, "AES encrypt failed: ${it.message}"); return false
        }
        val encPayload = BuctAesCrypto.encrypt(croypto, "{}")
        val body = FormBody.Builder()
            .add("username", user)
            .add("password", encPwd)
            .add("croypto", croypto)
            .add("execution", flowkey)
            .add("captcha_code", "")
            .add("captcha_payload", encPayload)
            .add("geolocation", "")
            .add("type", "UsernamePassword")
            .add("_eventId", "submit")
            .build()

        // 2) 提交登录，不跟随，抓 302 与 Set-Cookie
        val (code, location, setCookies) = client.newCall(
            Request.Builder().url(loginUrl)
                .header("User-Agent", UA).header("Device-Id", DEVICE_ID)
                .post(body).build()
        ).execute().use { resp ->
            Triple(resp.code, resp.header("Location").orEmpty(), resp.headers("Set-Cookie"))
        }
        Log.i(TAG, "3) login submit: HTTP $code -> ${location.take(90)}")
        val pageAfter = client.newCall(
            Request.Builder().url(loginUrl).header("User-Agent", UA).header("Device-Id", DEVICE_ID).get().build()
        ).execute().use { it.body?.string().orEmpty() }
        val ssoSecond = Regex("""id="sso-second">([^<]*)<""").find(pageAfter)?.groupValues?.get(1)?.trim()
        Log.i(TAG, "4) after login: sso-second=$ssoSecond (true 表示还在等短信)")
        if (code != 302) {
            Log.e(TAG, "登录未返回 302，可能仍要求二次验证或密码错误")
            return false
        }

        // 3) 提取统一认证 Cookie 注入 WebVPN
        val tgc = setCookies.firstOrNull { it.startsWith("SOURCEID_TGC=") }
            ?.substringBefore(';')?.substringAfter('=').orEmpty()
        val obj = setCookies.firstOrNull { it.startsWith("rg_objectid=") }
            ?.substringBefore(';')?.substringAfter('=').orEmpty()
        Log.i(TAG, "5) TGC len=${tgc.length} rg_objectid len=${obj.length}")
        if (tgc.isBlank()) {
            Log.e(TAG, "没有拿到 SOURCEID_TGC")
            return false
        }
        BuctWebVpn.updateSidCookies(
            buildString {
                append("SOURCEID_TGC=").append(tgc)
                if (obj.isNotBlank()) append("; rg_objectid=").append(obj)
            }
        )

        // 4) 换 VPN 票
        val ticket = BuctWebVpn.ensureTicket(forceRefresh = true)
        Log.i(TAG, "6) vpn ticket=${ticket?.take(16)}… failure=${BuctWebVpn.lastFailure()}")
        if (ticket.isNullOrBlank()) return false

        // 5) 校园卡：先探测 /index
        val probeResp = runCatching {
            OkHttpClient.Builder()
                .followRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build()
                .newCall(
                    Request.Builder().url("https://ecard.buct.edu.cn/index")
                        .header("User-Agent", UA)
                        .header("Cookie", BuctWebVpn.mergeTicketCookie(null, ticket))
                        .get().build()
                ).execute()
        }.getOrElse {
            Log.e(TAG, "7) ecard direct probe failed: ${it.message}"); null
        }
        if (probeResp != null) {
            val bodyText = probeResp.use { it.body?.string().orEmpty() }
            Log.i(TAG, "7) ecard/index HTTP ${probeResp.code} size=${bodyText.length} viaVpn=${probeResp.header(BuctWebVpn.HEADER_VIA_WEBVPN)}")
            Log.i(TAG, "   body=${bodyText.take(120).replace("\n", " ")}")
        }

        // 6) 走 App 内的 EcardClient（内部已 wrap WebVPN 拦截器）
        return try {
            EcardClient.clearSession()
            if (cardPwd.isNotBlank()) {
                EcardClient.login(user, cardPwd.toCharArray())
                Log.i(TAG, "8) ecard login OK")
            } else {
                Log.i(TAG, "8) 未提供 campus 卡密码，跳过登录")
                return false
            }
            val account = EcardClient.fetchAccount(user)
            Log.i(TAG, "9) account: ${account.name} 余额=${account.balanceYuan} 状态=${account.statusLabel} " +
                "卡号=${account.cardNo} 类型=${account.cardTypeName} 开卡=${account.createdAt} " +
                "单笔限额=${account.singleLimitYuan} 累计限额=${account.cumulativeLimitYuan}")
            val page1 = EcardClient.fetchTransactions(user, startDate = "2026-08-01", endDate = "2026-11-30")
            Log.i(TAG, "10) transactions total=${page1.total} rows=${page1.items.size}")
            page1.items.sortedByDescending { it.time }.take(5).forEach {
                Log.i(TAG, "    ${it.time}  ${it.amountYuan}  bal=${it.balanceYuan}  ${it.merchant}  ${it.type}")
            }
            dumpSurface(user)
            probeCampusNet(user)
            true
        } catch (e: Exception) {
            Log.e(TAG, "ecard failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    /**
     * 扫描 ecard 前端表面：抓 /index 的 HTML 与 JS，提取所有接口路径，
     * 并试几种 queryCommon 字典，看看还有哪些 buct-one 没用到的东西。
     */
    private fun dumpSurface(user: String) {
        val html = EcardClient.fetchIndexHtml()
        Log.i(TAG, "S1) index html size=${html.length}")
        if (html.isBlank()) return
        val visible = html
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        Log.i(TAG, "S1b) visible=${visible.take(700)}")
        val anchors = Regex("""<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { "${it.groupValues[2].replace(Regex("<[^>]+>"), "").trim()}=>${it.groupValues[1]}" }
            .filter { it.length > 3 }
            .toList()
        if (anchors.isNotEmpty()) Log.i(TAG, "S1c) links=${anchors.take(25)}")

        val scripts = Regex("""<script[^>]+src=["']([^"']+)["']""")
            .findAll(html).map { it.groupValues[1] }.toList()
        Log.i(TAG, "S2) scripts=${scripts.take(10)}")

        val apis = sortedSetOf<String>()
        // HTML 内联的接口
        Regex("""["'](/(?:business|core|common|sys|api|card|user)/[A-Za-z0-9_]+)["']""")
            .findAll(html).forEach { apis.add(it.groupValues[1]) }
        Log.i(TAG, "S4) apis(${apis.size})=${apis.toList()}")

        // 原始流水：确认字段全貌
        Log.i(TAG, "S7) raw tx=${EcardClient.probeRawTransaction(user).take(900)}")
        // 卡类型字典
        Log.i(TAG, "S8) acctype=${EcardClient.probeCommon("acctype").take(700)}")
        // 其他可能的字典
        for (names in listOf("tradetype", "dept", "paytype", "cardtype")) {
            Log.i(TAG, "S6) queryCommon($names)=${EcardClient.probeCommon(names).take(200)}")
        }
    }

    /** 抓校园网网费（tree.buct.edu.cn 与 :8800 自服务），验证 WebVPN 对非标准端口的支持。 */
    private fun probeCampusNet(user: String) {
        val client = BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        )
        val now = System.currentTimeMillis()
        val radUrl = "https://tree.buct.edu.cn/cgi-bin/rad_user_info?callback=cb&_=$now"
        val rad = runCatching {
            client.newCall(Request.Builder().url(radUrl).header("User-Agent", UA).get().build())
                .execute().use { it.body?.string().orEmpty() }
        }.getOrElse { "ERR:${it.message}" }
        Log.i(TAG, "N1) rad_user_info=${rad.take(600).replace("\n", " ")}")

        val data = android.util.Base64.encodeToString(
            "zh-CN:$user".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        )
        val ssoUrl = "http://tree.buct.edu.cn:8800/site/sso?data=${URLEncoder.encode(data, "UTF-8")}"
        val sso = runCatching {
            client.newCall(Request.Builder().url(ssoUrl).header("User-Agent", UA).get().build())
                .execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    "HTTP ${resp.code} loc=${resp.header("Location")?.take(120)} size=${body.length} " +
                        "viaVpn=${resp.header(BuctWebVpn.HEADER_VIA_WEBVPN)}"
                }
        }.getOrElse { "ERR:${it.message}" }
        Log.i(TAG, "N2) 8800/sso=${sso.take(320)}")

        val home = runCatching {
            client.newCall(
                Request.Builder().url("http://tree.buct.edu.cn:8800/home").header("User-Agent", UA).get().build()
            ).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val text = body
                    .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                "HTTP ${resp.code} size=${body.length} viaVpn=${resp.header(BuctWebVpn.HEADER_VIA_WEBVPN)} text=${text.take(600)}"
            }
        }.getOrElse { "ERR:${it.message}" }
        Log.i(TAG, "N3) 8800/home=$home")
    }

    private fun toast(msg: String) {
        runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }
}
