package com.buct.course.toolbox.campusnet

import com.buct.course.login.BuctWebVpn
import com.buct.course.login.MatchingMemoryCookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.IOException
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

/** 自服务账号与本机认证出口是两个概念。只读本人已登录的自服务首页，不从 IP 查询推断身份。 */
internal object CampusSelfService {
    val home = "http://tree.buct.edu.cn:8800/home".toHttpUrl()
    val login = home.resolve("/login")!!
    private val jar = MatchingMemoryCookieJar()
    private var jarOwner: String = ""

    private fun checkJarOwner() {
        val owner = BuctWebVpn.owner()
        if (jarOwner != owner) {
            jar.clear()
            jarOwner = owner
        }
    }

    private val http by lazy {
        BuctWebVpn.wrap(
            OkHttpClient.Builder().cookieJar(jar).followRedirects(false).followSslRedirects(false)
                .callTimeout(12, TimeUnit.SECONDS).build()
        )
    }

    class LoginRequired : IOException("请登录学校校园网自服务，校外即可查询本人账号")
    class Unverified : IOException("自服务未能核对本人账号，未展示返回的数据")
    class LoginFailed(message: String) : IOException(message)
    class AlreadyLoggedIn : IOException("已登录校园网自服务")

    /** 一次原生登录所需的页面参数与验证码。只在内存中使用，不落盘。 */
    class LoginPage internal constructor(
        internal val client: OkHttpClient,
        internal val csrfName: String,
        internal val csrfToken: String,
        internal val publicKey: String,
        val captcha: ByteArray
    )

    private fun loginClient(): OkHttpClient {
        checkJarOwner()
        return BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .cookieJar(jar)
                .followRedirects(false).followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()
        )
    }

    private fun request(url: HttpUrl, referer: HttpUrl? = null): Request.Builder =
        Request.Builder().url(url)
            .header("User-Agent", BuctWebVpn.SID_PORTAL_UA)
            .apply { if (referer != null) header("Referer", referer.toString()) }

    /** 读取自服务登录页，解析 CSRF、RSA 公钥并加载验证码图片。 */
    fun beginLogin(): LoginPage {
        val client = loginClient()
        val html = client.newCall(
            request(login).header("Accept", "text/html,application/xhtml+xml").build()
        ).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw LoginFailed("自服务登录页无法访问（HTTP ${response.code}）")
            }
            if (response.isRedirect) {
                val loc = response.header("Location").orEmpty()
                val path = loc.toHttpUrlOrNull()?.encodedPath ?: loc.substringBefore('?')
                // 已登录时 /login 会直接跳到首页，不必再输入账号密码。
                if (path != "/login" && path != "/site/login") throw AlreadyLoggedIn()
                throw LoginFailed("自服务登录页重定向异常")
            }
            if (!response.isSuccessful) throw LoginFailed("自服务登录页暂不可用（HTTP ${response.code}）")
            response.body?.string().orEmpty()
        }
        val parsed = parseLoginPage(html) ?: throw LoginFailed("自服务登录页结构已变化")
        val captchaUrl = resolveLoginUrl(parsed.captchaSrc) ?: throw LoginFailed("验证码地址无效")
        if (!BuctWebVpn.isCampusOnlyUrl(captchaUrl)) {
            throw LoginFailed("验证码地址异常 ${captchaUrl.scheme}://${captchaUrl.host}:${captchaUrl.port}${captchaUrl.encodedPath}")
        }
        val captcha: ByteArray = client.newCall(
            request(captchaUrl, login).header("Accept", "image/*").build()
        ).execute().use { response ->
            if (!response.isSuccessful) throw LoginFailed("验证码加载失败（HTTP ${response.code}）")
            response.body?.bytes() ?: ByteArray(0)
        }
        if (!looksLikeImage(captcha)) throw LoginFailed("验证码响应异常，请稍后重试")
        return LoginPage(client, parsed.csrfName, parsed.csrfToken, parsed.publicKey, captcha)
    }

    /** 提交原生登录表单；成功后用同一会话读取首页并核对账号归属。 */
    fun submitLogin(page: LoginPage, username: String, password: String, verifyCode: String): CampusNetStatus {
        val encrypted = encryptPassword(page.publicKey, password)
        val body = FormBody.Builder()
            .add(page.csrfName, page.csrfToken)
            .add("LoginForm[username]", username)
            .add("LoginForm[password]", encrypted)
            .add("LoginForm[verifyCode]", verifyCode)
            .add("login-button", "登录")
            .build()
        page.client.newCall(
            request(login, login)
                .header("Accept", "text/html,application/xhtml+xml")
                .post(body).build()
        ).execute().use { response ->
            when {
                // Yii2 登录成功会 302 跳转；失败则原页返回并带错误提示。
                response.isRedirect -> Unit
                response.isSuccessful -> throw LoginFailed(loginError(response.body?.string().orEmpty()))
                else -> throw LoginFailed("登录请求失败（HTTP ${response.code}）")
            }
        }
        return fetchWith(page.client, username, username)
    }

    /**
     * 经 WebVPN 返回的登录页会把页面内链接改写成网关前缀（如 /http-8800/<加密主机>/site/captcha），
     * 这里还原成自服务真实地址，后续请求才能再次命中白名单并走网关。
     */
    internal fun resolveLoginUrl(raw: String): HttpUrl? {
        val resolved = login.resolve(raw.trim()) ?: return null
        val prefix = "/http-8800/"
        val path = resolved.encodedPath
        if (!path.startsWith(prefix)) return resolved
        val rest = path.removePrefix(prefix)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val hexHost = rest.substring(0, slash)
        if (BuctWebVpn.decryptHost(hexHost) != login.host) return null
        val suffix = rest.substring(slash)
        val query = resolved.encodedQuery
        val rebuilt = buildString {
            append(login.scheme).append("://").append(login.host).append(":").append(login.port)
            append(suffix)
            if (query != null) append('?').append(query)
        }
        return rebuilt.toHttpUrlOrNull()
    }

    internal data class LoginForm(
        val csrfName: String,
        val csrfToken: String,
        val publicKey: String,
        val captchaSrc: String
    )

    internal fun parseLoginPage(html: String): LoginForm? {
        val doc = Jsoup.parse(html)
        val form = doc.selectFirst("form#login-form") ?: doc.selectFirst("form") ?: return null
        val csrf = form.selectFirst("input[type=hidden][name^=_csrf]") ?: return null
        val csrfName = csrf.attr("name").trim()
        val csrfToken = csrf.attr("value").trim()
        val publicKey = form.selectFirst("#public")?.attr("value").orEmpty().trim()
        val captchaSrc = form.selectFirst("#loginform-verifycode-image")?.attr("src").orEmpty().trim()
        if (csrfName.isBlank() || csrfToken.isBlank() || publicKey.isBlank() || captchaSrc.isBlank()) return null
        return LoginForm(csrfName, csrfToken, publicKey, captchaSrc)
    }

    /** 与登录页 JSEncrypt 一致：公钥为 X.509 PEM，填充为 PKCS#1 v1.5，结果 Base64。 */
    internal fun encryptPassword(publicKeyPem: String, password: String): String {
        val base64 = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val keyBytes = base64.decodeBase64()?.toByteArray() ?: throw LoginFailed("公钥格式无效")
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.doFinal(password.toByteArray(Charsets.UTF_8)).toByteString().base64()
    }

    private fun looksLikeImage(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val jpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        val png = bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        val gif = bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        val bmp = bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()
        return jpeg || png || gif || bmp
    }

    private fun loginError(html: String): String {
        val doc = Jsoup.parse(html)
        val messages = doc.select(".help-block, .help-block-error, .error-summary li, .alert-danger li")
            .map { it.text().trim() }.filter { it.isNotEmpty() }.distinct()
        return messages.joinToString("；").takeIf { it.isNotBlank() }?.take(80)
            ?: "账号、密码或验证码不正确"
    }

    fun fetch(student: String, loginName: String): CampusNetStatus {
        checkJarOwner()
        return fetchWith(http, student, loginName)
    }

    private fun fetchWith(client: OkHttpClient, student: String, loginName: String): CampusNetStatus {
        val req = request(home).header("Cache-Control", "no-store").build()
        client.newCall(req).execute().use { response ->
            if (response.header(BuctWebVpn.HEADER_VIA_WEBVPN) != "1") throw Unverified()
            if (response.isRedirect || response.code == 401 || response.code == 403) throw LoginRequired()
            if (!response.isSuccessful) throw IOException("自服务暂不可用")
            return parse(response.body?.string().orEmpty(), student, loginName)
        }
    }

    private val number = Regex("""-?\d+(?:\.\d+)?""")
    private val accountLabel = Regex("""^(?:上网|用户|校园网|登录)?(?:账号|帐号|用户名|学号|用户)[:：]?$""")
    private val inlineAccount = Regex("""(?:^|\s)(?:登录账号|上网账号|用户账号|用户名|账号|帐号|学号)\s*[:：]\s*([a-zA-Z0-9_.@-]+)(?=\s|$)""")

    fun parse(html: String, student: String, loginName: String): CampusNetStatus {
        val doc = Jsoup.parse(html)
        if (doc.selectFirst("input[type=password]") != null) throw LoginRequired()
        if (doc.selectFirst("#w3-container, #w1-container") == null) throw Unverified()
        val identities = mutableSetOf<String>()
        var wallet: Double? = null
        fun money(text: String) = number.find(text.replace(",", ""))?.value?.toDoubleOrNull()
        for (li in doc.select("li.list-group-item, .form-group, .user-info")) {
            val label = li.selectFirst("label")?.text()?.trim().orEmpty()
            val clean = li.clone().apply { select("label, a, script, style").remove() }.text().trim()
            if (accountLabel.matches(label) && clean.isNotBlank()) identities.add(clean)
            if ("电子钱包" in label) wallet = money(clean)
        }
        inlineAccount.findAll(doc.body().text()).forEach { identities.add(it.groupValues[1]) }
        // 只在明确的账号位置核对，流水、同名同学或表格中偶然出现的数字均不能证明归属。
        if (identities.isEmpty()) {
            for (node in doc.select(".navbar .username, .user-panel .info, .navbar .user-menu, .user-header, .navbar .dropdown-toggle")) {
                val name = node.ownText().trim()
                if (name.matches(Regex("[a-zA-Z0-9_.@-]*[0-9][a-zA-Z0-9_.@-]*"))) identities.add(name)
            }
        }
        if (identities.isEmpty() || !identities.all { CampusNetParser.belongsTo(it, student, loginName) }) throw Unverified()

        fun rows(id: String) = doc.select("#$id table tbody tr").filter {
            it.selectFirst(".empty, td[colspan]") == null && it.select("td").size > 1
        }
        val devices = rows("w1-container")
        val product = rows("w3-container").firstOrNull()
        fun cell(seq: Int): String {
            val td: Element = product?.selectFirst("td[data-col-seq=$seq]")
                ?: product?.select("td")?.getOrNull(seq) ?: return ""
            return td.text().trim().takeUnless { it == "-" }.orEmpty()
        }
        if (product == null && devices.isEmpty() && wallet == null) throw Unverified()
        return CampusNetStatus(
            online = devices.isNotEmpty(), username = identities.first(),
            productsName = cell(1), billingName = cell(2), trafficText = cell(3), durationText = cell(4),
            balanceYuan = money(cell(7)), walletYuan = wallet, onlineDeviceTotal = devices.size,
            capturedAtMillis = System.currentTimeMillis(), selfService = true
        )
    }
}
