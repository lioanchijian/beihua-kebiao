package com.buct.course.portal

import com.buct.course.academic.AcademicSessionStore
import com.buct.course.finance.FinanceClient
import com.buct.course.meol.MeolClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 一次登录，全站通行。
 *
 * 用户只需要在统一认证页登录一次，拿到 `SOURCEID_TGC`，之后本类用 TGC 依次换取
 * 各业务系统的本地会话（Cookie 存入 [AcademicSessionStore]）。
 *
 * 各系统登录方式：
 * - 教务 / 门户 / 北化在线 / 二课 / 实践 / 体测：标准 CAS
 *   `sidportal/login?service=<系统地址>` → 302 → 系统种 Cookie
 * - 财务：`cwmh/dlpt/caslogin.aspx` → `jump.aspx` → `cwcx`（见 [FinanceClient]）
 * - 网费：`tree:8800/site/sso?data=base64("zh-CN:学号")`，免密（见 [CampusNetClient]）
 */
object PortalSsoManager {

    private const val SID = "https://sidportal.buct.edu.cn"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"

    data class Target(
        val key: String,
        val label: String,
        val baseUrl: String,
        /** CAS service 参数 */
        val service: String
    )

    data class SsoResult(
        val succeeded: List<String> = emptyList(),
        val failed: Map<String, String> = emptyMap()
    ) {
        val allOk: Boolean get() = failed.isEmpty()
        val summary: String
            get() = buildString {
                append("成功 ").append(succeeded.size)
                if (failed.isNotEmpty()) {
                    append("，失败 ").append(failed.size).append("：")
                    append(failed.entries.joinToString("；") { "${it.key}(${it.value})" })
                }
            }
    }

    /**
     * 标准 CAS 系统。财务和网费单独处理。
     *
     * 不含教务：教务会话由现有登录流程（[com.buct.course.academic.AcademicGatewayFactory.importCookie]）建立，
     * 这里再建一份只会多出一条谁也不用的会话。
     */
    private val casTargets = listOf(
        Target("portal", "i北化", "https://i.buct.edu.cn", "https://i.buct.edu.cn/"),
        Target(
            "meol", "北化在线", "https://course.buct.edu.cn",
            "https://course.buct.edu.cn/meol/homepage/common/sso_login.jsp"
        ),
        Target("scs", "第二课堂", "https://scs.buct.edu.cn", "https://scs.buct.edu.cn/"),
        Target("sjcx", "实践教学", "https://sjcx.buct.edu.cn", "https://sjcx.buct.edu.cn/"),
        Target("tygl", "体测", "https://tygl.buct.edu.cn", "https://tygl.buct.edu.cn/")
    )

    /**
     * 从 sidportal 的 Cookie 头里拆出 TGC 和其它 Cookie。
     *
     * 登录网关回调给的是一整串 `SOURCEID_TGC=...; rg_objectid=...`，这里拆成
     * `(tgc, 其余部分)`，分别传给 [loginAll]。
     */
    fun parseTgc(cookieHeader: String): Pair<String, String> {
        val parts = cookieHeader.split(';').map { it.trim() }.filter { it.contains('=') }
        val tgc = parts.firstOrNull { it.startsWith("SOURCEID_TGC=") }
            ?.substringAfter('=').orEmpty()
        val rest = parts.filterNot { it.startsWith("SOURCEID_TGC=") }.joinToString("; ")
        return tgc to rest
    }

    /**
     * 全站会话的 key：在教务 accountKey 后面拼 `#sso:<系统>`。
     *
     * [AcademicSessionStore] 只按 (schoolId, accountKey) 找会话，而且 baseUrl 不同就会把旧会话作废。
     * 各系统必须各用各的 key，否则会互相顶掉，还会把教务自己的会话冲没。
     */
    fun sessionKey(accountKey: String, targetKey: String): String = "$accountKey#sso:$targetKey"

    /** 退出登录 / 切换账号时调用：清掉全站 SSO 建立的全部会话（含各客户端内存里的 token）。 */
    fun clearAll(store: AcademicSessionStore, schoolId: String, accountKey: String) {
        casTargets.forEach { store.invalidate(schoolId, sessionKey(accountKey, it.key)) }
        FinanceClient.clearSession()
        CampusNetClient.clearSession()
        MeolClient.clearSession()
    }

    /**
     * 用统一认证 TGC 登录全部系统。
     *
     * @param store 会话仓库（Cookie 会写进对应 host 的 AcademicSession）
     * @param schoolId 学校标识（用于会话 key）
     * @param accountKey 账号 key（与登录页一致）
     * @param tgc sidportal 的 SOURCEID_TGC
     * @param sidCookies sidportal 其它 Cookie（rg_objectid、SESSION 等，拼成 "a=b; c=d"）
     * @param userId 学号，用于网费免密 SSO
     */
    fun loginAll(
        store: AcademicSessionStore,
        schoolId: String,
        accountKey: String,
        tgc: String,
        sidCookies: String,
        userId: String
    ): SsoResult {
        if (tgc.isBlank()) return SsoResult(failed = mapOf("统一认证" to "缺少 TGC"))

        val succeeded = mutableListOf<String>()
        val failed = linkedMapOf<String, String>()

        // 1) 标准 CAS 系统
        for (target in casTargets) {
            val session = store.session(schoolId, sessionKey(accountKey, target.key), target.baseUrl)
            val result = runCatching { casLogin(session.cookies, target, tgc, sidCookies) }
            if (result.getOrNull() == true) {
                succeeded += target.label
            } else {
                failed[target.label] = result.exceptionOrNull()?.message ?: "未通过"
            }
        }

        // 2) 财务（cwcx）
        val finance = runCatching { FinanceClient.login(tgc, sidCookies) }
        if (finance.isSuccess) succeeded += "财务" else {
            failed["财务"] = finance.exceptionOrNull()?.message ?: "失败"
        }

        // 3) 网费（tree:8800 免密）
        if (userId.isNotBlank()) {
            val net = runCatching { CampusNetClient.login(userId) }
            if (net.getOrNull() == true) succeeded += "网费" else {
                failed["网费"] = net.exceptionOrNull()?.message ?: "失败"
            }
        }

        return SsoResult(succeeded = succeeded, failed = failed)
    }

    private fun casLogin(
        cookieJar: okhttp3.CookieJar,
        target: Target,
        tgc: String,
        sidCookies: String
    ): Boolean {
        val client = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()

        val url = "$SID/login?service=${URLEncoder.encode(target.service, "UTF-8")}"
        val cookieHeader = buildString {
            append("SOURCEID_TGC=").append(tgc)
            if (sidCookies.isNotBlank()) append("; ").append(sidCookies)
        }
        val req = Request.Builder()
            .url(url)
            .header("Cookie", cookieHeader)
            .header("User-Agent", UA)
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            if (isLoginPage(body)) throw IOException("仍停留在登录页")
            return true
        }
    }

    /** 简单判断返回的是不是统一认证登录页。 */
    private fun isLoginPage(html: String): Boolean {
        if (html.isBlank()) return false
        val markers = listOf("login-page-flowkey", "统一身份认证", "请输入密码", "login-croypto")
        return markers.count { html.contains(it) } >= 2
    }
}
