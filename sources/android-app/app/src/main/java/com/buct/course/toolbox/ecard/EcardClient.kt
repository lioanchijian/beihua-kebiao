package com.buct.course.toolbox.ecard

import android.util.Base64
import com.buct.course.login.BuctTlsTrustManager
import com.buct.course.login.BuctWebVpn
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 校园卡密码错误 / 账号异常等需要用户处理的错误。 */
class EcardAuthException(message: String) : IOException(message)

/** 校园卡会话失效，需要重新登录。 */
class EcardSessionExpiredException(message: String) : IOException(message)

data class EcardAccount(
    val name: String,
    val idserial: String,
    /** 余额，单位元 */
    val balanceYuan: Double,
    val cardNo: String,
    /** 卡状态代码：1 正常 / 2 挂失 / 3 冻结 / 4 销户 / 5 预销户 / 6 手工冻结 */
    val cardStatus: String,
    val cardTypeName: String,
    val createdAt: String,
    val effectiveDate: String,
    /** 单笔消费限额，单位元 */
    val singleLimitYuan: Double,
    /** 累计消费限额，单位元 */
    val cumulativeLimitYuan: Double
) {
    val statusLabel: String
        get() = when (cardStatus.trim()) {
            "1" -> "正常"
            "2" -> "已挂失"
            "3" -> "已冻结"
            "4" -> "已销户"
            "5" -> "预销户"
            "6" -> "手工冻结"
            "" -> "状态未知"
            else -> "状态($cardStatus)"
        }
}

data class EcardTransaction(
    val time: String,
    /** 交易金额，单位元；消费为负，充值为正 */
    val amountYuan: Double,
    /** 交易后余额，单位元；接口未给则为 null */
    val balanceYuan: Double?,
    val merchant: String,
    val type: String
)

data class EcardTradePage(
    val items: List<EcardTransaction>,
    val total: Int,
    val hasMore: Boolean
)

/**
 * 新中新校园卡查询平台（ecard.buct.edu.cn）客户端。
 *
 * 该域名仅限校内/VPN 访问（校外直接 403 "Please visit this site via VPN!"），
 * 因此统一通过 [BuctWebVpn.wrap] 走「直连优先 + 失败降级」。
 *
 * 加密方式：
 * - 请求：随机 16 位字母数字 AES key，AES/ECB/PKCS5 加密业务 JSON；
 *         RSA/ECB/PKCS1 加密该 AES key；两者组成 {"data":..., "aesKey":...}
 * - 响应 resultData：AES/ECB/PKCS5 或 AES/CBC/ZeroPadding（按内容自适应）
 */
object EcardClient {

    private const val BASE_URL = "https://ecard.buct.edu.cn"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private const val ORG_ID = "2"
    private const val ORGAN_CODE = "11111"

    /** VPN 模式下 cookie 由 WebVPN 层托管，本地不持有 webportal。 */
    private const val WEBVPN_MANAGED_COOKIE = "__webvpn_managed__"

    private val RESULT_AES_KEY = "abcdef0123456789".toByteArray(Charsets.ISO_8859_1)
    private val RESULT_AES_IV = "0123456789abcdef".toByteArray(Charsets.ISO_8859_1)

    private val PUBLIC_KEY_REGEX = Regex("""rasPublicKey['"]\s*,\s*['"]([^'"]+)['"]""")

    private const val AES_KEY_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
    private val random = SecureRandom()

    private val trustManager = BuctTlsTrustManager()

    private val client: OkHttpClient by lazy {
        BuctWebVpn.wrap(
            OkHttpClient.Builder()
                .sslSocketFactory(trustManager.sslSocketFactory(), trustManager)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        )
    }

    private val sessionLock = Any()

    @Volatile
    private var webportalCookie: String = ""

    @Volatile
    private var rsaPublicKey: String = ""

    fun hasSession(): Boolean = webportalCookie.isNotBlank() && rsaPublicKey.isNotBlank()

    fun clearSession() {
        synchronized(sessionLock) {
            webportalCookie = ""
            rsaPublicKey = ""
        }
    }

    /** 从上次保存的会话恢复（webportal cookie + RSA 公钥）。 */
    fun restoreSession(cookie: String, publicKey: String) {
        synchronized(sessionLock) {
            webportalCookie = cookie.trim()
            if (publicKey.isNotBlank()) rsaPublicKey = publicKey.trim()
        }
    }

    fun exportSession(): Pair<String, String> = synchronized(sessionLock) {
        webportalCookie to rsaPublicKey
    }

    /**
     * 登录校园卡平台。
     *
     * @param idserial 学工号
     * @param password 校园卡密码（默认身份证后六位，字母用 1 代替）
     */
    fun login(idserial: String, password: CharArray) {
        val cleanId = idserial.trim()
        if (cleanId.isEmpty() || password.isEmpty()) {
            password.fill('\u0000')
            throw EcardAuthException("请输入学工号与校园卡密码")
        }
        val encryptedBody: String
        try {
            fetchInitSession(preserveExistingCookie = false)
            if (webportalCookie.isBlank()) throw IOException("未获取到校园卡会话 Cookie")
            val payload = JSONObject().apply {
                put("username", cleanId)
                put("password", String(password))
                put("orgid", ORG_ID)
                put("organcode", ORGAN_CODE)
                put("type", "idserial")
            }.toString()
            encryptedBody = encryptEnvelope(payload, rsaPublicKey)
        } finally {
            password.fill('\u0000')
        }

        val root = postJson("/business/loginWebUser", encryptedBody, throwAuthOnFail = true)
        if (!root.optBoolean("success", false)) {
            throw EcardAuthException(mapErrorMessage(root.optString("message", "")))
        }
    }

    /** 校园卡默认查询密码：身份证后六位，字母用数字 1 代替。身份证号不合法时返回 null。 */
    fun defaultPasswordFor(idCard: String): String? {
        val clean = idCard.trim()
        if (clean.length != 18) return null
        return clean.takeLast(6).map { if (it.isDigit()) it else '1' }.joinToString("")
    }

    /**
     * 用身份证后六位登录（学校默认密码）。
     *
     * 身份证号来自教务学籍页（[com.buct.course.academic.AcademicGatewayFactory.fetchStudentIdCard]）。
     *
     * @return true 登录成功；false 表示用户已修改密码，需要引导手动输入。
     */
    fun loginWithIdCard(idserial: String, idCard: String): Boolean {
        val password = defaultPasswordFor(idCard) ?: return false
        return try {
            login(idserial, password.toCharArray())
            true
        } catch (_: EcardAuthException) {
            false
        }
    }

    /** 查询余额与卡信息。 */
    fun fetchAccount(idserial: String): EcardAccount {
        val cleanId = idserial.trim()
        if (cleanId.isEmpty()) throw EcardSessionExpiredException("缺少学工号，请重新登录校园卡")
        if (webportalCookie.isBlank()) throw EcardSessionExpiredException("校园卡会话未建立，请重新登录")
        if (rsaPublicKey.isBlank()) fetchInitSession(preserveExistingCookie = true)

        val encrypted = encryptEnvelope(JSONObject().put("idserial", cleanId).toString(), rsaPublicKey)
        val root = postJson("/core/getCardUserInfoByIdserial", encrypted, throwAuthOnFail = false)
        if (!root.optBoolean("success", false)) {
            val code = root.optString("message", "")
            if (code.equals("WEB20004", true)) throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
            throw IOException(mapErrorMessage(code))
        }
        val raw = root.optString("resultData", "")
        if (raw.isBlank()) throw IOException("校园卡账户接口返回空数据")
        return parseAccount(decryptResultData(raw))
    }

    /**
     * 分页查询流水（pageNumber 从 0 开始）。
     * WEB20006（无匹配记录）视为正常空列表。
     */
    fun fetchTransactions(
        idserial: String,
        startDate: String,
        endDate: String,
        tradeType: String = "-1",
        pageNumber: Int = 0,
        pageSize: Int = 20
    ): EcardTradePage {
        val cleanId = idserial.trim()
        if (cleanId.isEmpty() || webportalCookie.isBlank()) {
            throw EcardSessionExpiredException("校园卡会话未建立，请重新登录")
        }
        val body = JSONObject().apply {
            put("starttime", startDate)
            put("endtime", endDate)
            put("tradetype", tradeType)
            put("datetype", "1")
            put("pageNumber", pageNumber.coerceAtLeast(0))
            put("pageSize", pageSize.coerceIn(1, 50))
            put("idserial", cleanId)
        }.toString()

        val root = postJson("/business/thirdQuerSelfTrade", body, throwAuthOnFail = false)
        if (!root.optBoolean("success", false)) {
            val code = root.optString("message", "")
            if (code.equals("WEB20006", true)) return EcardTradePage(emptyList(), 0, false)
            if (code.equals("WEB20004", true)) throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
            throw IOException(mapErrorMessage(code))
        }
        return parseTransactions(root.optJSONObject("resultData"), pageNumber, pageSize)
    }

    // ---------------- 内部实现 ----------------

    private fun fetchInitSession(preserveExistingCookie: Boolean) {
        val builder = Request.Builder()
            .url("$BASE_URL/index")
            .get()
            .header("User-Agent", USER_AGENT)
        val existing = webportalCookie
        if (preserveExistingCookie && existing.isNotBlank() && existing != WEBVPN_MANAGED_COOKIE) {
            builder.header("Cookie", "webportal=$existing")
        }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("校园卡登录页访问失败（HTTP ${resp.code}）")
            val cookie = extractCookie(resp.headers("Set-Cookie"), "webportal")
            val html = resp.body?.string().orEmpty()
            val pubKey = PUBLIC_KEY_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?.replace("\\/", "/")?.trim().orEmpty()
            if (pubKey.isBlank()) throw IOException("未从校园卡页面提取到加密公钥（可能已改版）")
            synchronized(sessionLock) {
                rsaPublicKey = pubKey
                if (!preserveExistingCookie || webportalCookie.isBlank()) {
                    when {
                        cookie.isNotBlank() -> webportalCookie = cookie
                        // VPN 代理下服务端不下发 webportal，会话由 WebVPN 票据维持
                        resp.header(BuctWebVpn.HEADER_VIA_WEBVPN) == "1" ->
                            webportalCookie = WEBVPN_MANAGED_COOKIE
                    }
                }
            }
        }
    }

    private fun postJson(path: String, body: String, throwAuthOnFail: Boolean): JSONObject {
        val cookie = webportalCookie
        if (cookie.isBlank()) throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
        val builder = Request.Builder()
            .url("$BASE_URL$path")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("Origin", BASE_URL)
            .header("Referer", "$BASE_URL/index")
            .header("X-Requested-With", "XMLHttpRequest")
        // VPN 托管模式下不要手动塞 webportal，交给 WebVPN 票据
        if (cookie != WEBVPN_MANAGED_COOKIE) builder.header("Cookie", "webportal=$cookie")
        val req = builder.build()

        client.newCall(req).execute().use { resp ->
            val rotated = extractCookie(resp.headers("Set-Cookie"), "webportal")
            if (rotated.isNotBlank()) webportalCookie = rotated
            if (resp.code in 300..399) {
                if (throwAuthOnFail) throw EcardAuthException("登录请求被拒绝（HTTP ${resp.code}）")
                throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
            }
            if (resp.code == 401 || resp.code == 403) {
                if (throwAuthOnFail) throw EcardAuthException("校园卡登录被拒绝（HTTP ${resp.code}）")
                throw EcardSessionExpiredException("校园卡会话已过期，请重新登录")
            }
            if (!resp.isSuccessful) throw IOException("校园卡接口请求失败（HTTP ${resp.code}）")
            val text = resp.body?.string().orEmpty().trim()
            if (!text.startsWith("{")) {
                if (throwAuthOnFail) throw EcardAuthException("校园卡登录响应异常，请检查网络")
                throw EcardSessionExpiredException("校园卡会话已失效，请重新登录")
            }
            return try {
                JSONObject(text)
            } catch (e: Exception) {
                throw IOException("校园卡响应 JSON 解析失败", e)
            }
        }
    }

    private fun encryptEnvelope(plainJson: String, rawPublicKey: String): String {
        val aesKey = generateAesKey(16)
        val data = encryptAesEcb(plainJson.toByteArray(Charsets.UTF_8), aesKey)
        val key = encryptRsaPkcs1(aesKey.toByteArray(Charsets.UTF_8), parsePublicKey(rawPublicKey))
        return JSONObject().apply {
            put("data", data)
            put("aesKey", key)
        }.toString()
    }

    private fun generateAesKey(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) { sb.append(AES_KEY_ALPHABET[random.nextInt(AES_KEY_ALPHABET.length)]) }
        return sb.toString()
    }

    private fun encryptAesEcb(plain: ByteArray, asciiKey: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(asciiKey.toByteArray(Charsets.UTF_8), "AES"))
        return Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)
    }

    private fun parsePublicKey(raw: String): PublicKey {
        val cleaned = raw
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("""\s+"""), "")
        if (cleaned.isEmpty()) throw IOException("校园卡 RSA 公钥为空")
        val bytes = Base64.decode(cleaned, Base64.DEFAULT)
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(bytes))
    }

    private fun encryptRsaPkcs1(plain: ByteArray, publicKey: PublicKey): String {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP)
    }

    /**
     * resultData 解密：先按 AES/CBC/ZeroPadding（固定 key/iv）解，失败再退回 AES/ECB。
     */
    private fun decryptResultData(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) return trimmed

        val bytes = try {
            Base64.decode(trimmed, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw IOException("校园卡响应数据格式异常", e)
        }

        val cbc = runCatching {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(RESULT_AES_KEY, "AES"),
                IvParameterSpec(RESULT_AES_IV)
            )
            trimTrailingZeros(cipher.doFinal(bytes))
        }.getOrNull()
        if (cbc != null && cbc.isNotEmpty() && (cbc.startsWith("{") || cbc.startsWith("["))) return cbc

        val ecb = runCatching {
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(RESULT_AES_KEY, "AES"))
            trimTrailingZeros(cipher.doFinal(bytes))
        }.getOrNull()
        if (ecb != null && ecb.isNotEmpty()) return ecb

        // 兜底：结果可能是明文（部分接口直接回 JSON）
        return String(bytes, Charsets.UTF_8).trim()
    }

    private fun trimTrailingZeros(bytes: ByteArray): String {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        return String(bytes, 0, end, Charsets.UTF_8).trim()
    }

    private fun parseAccount(json: String): EcardAccount {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw IOException("解析校园卡账户 JSON 失败", e)
        }
        val account = root.optJSONObject("accountinfo")
            ?: throw IOException("未获取到校园卡账户信息")
        val user = account.optJSONObject("cardUserinfo")

        val cards = mutableListOf<JSONObject>()
        root.optJSONArray("cardinfos")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(cards::add)
        }
        root.optJSONObject("cardinfos")?.let { single ->
            if (single.has("accstatus") || single.has("cardtype")) {
                cards.add(single)
            } else {
                val keys = single.keys()
                while (keys.hasNext()) {
                    single.optJSONObject(keys.next())?.let(cards::add)
                }
            }
        }
        // 优先取正常状态的卡（accstatus=1），否则取第一张
        val card = cards.firstOrNull { it.optString("accstatus").trim() == "1" } ?: cards.firstOrNull()

        val balanceFen = optLongFlexible(account, "balance")
        val cardTypeCode = card?.optString("cardtype", "").orEmpty().trim()
        return EcardAccount(
            name = user?.optString("username", "").orEmpty().trim(),
            idserial = user?.optString("idserial", "").orEmpty().trim(),
            balanceYuan = balanceFen / 100.0,
            cardNo = (card?.optString("cardno", "") ?: card?.optString("cardid", "")).orEmpty().trim(),
            cardStatus = card?.optString("accstatus", "").orEmpty().trim(),
            cardTypeName = if (cardTypeCode.isBlank()) "校园卡" else "校园卡($cardTypeCode)",
            createdAt = account.optString("createdate", "").trim().substringBefore(' '),
            effectiveDate = card?.optString("effectdate", "").orEmpty().trim().substringBefore(' '),
            singleLimitYuan = optLongFlexible(card ?: JSONObject(), "maxconsamt") / 100.0,
            cumulativeLimitYuan = optLongFlexible(card ?: JSONObject(), "maxconstolamt") / 100.0
        )
    }

    private fun parseTransactions(resultObj: JSONObject?, pageNumber: Int, pageSize: Int): EcardTradePage {
        if (resultObj == null) return EcardTradePage(emptyList(), 0, false)
        val total = resultObj.optInt("total", 0)
        val rows = resultObj.optJSONArray("rows")
        val items = mutableListOf<EcardTransaction>()
        if (rows != null) {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                // 字段名与学校接口对齐：txdate / txamt / mername / txname / summary
                val amountFen = optLongFlexible(row, "txamt")
                val balanceFen = optLongFlexibleOrNull(row, "balance")
                val txCode = row.optString("txcode", "").trim()
                val txName = row.optString("txname", "").trim()
                val merName = row.optString("mername", "").trim()
                val summary = row.optString("summary", "").trim()
                items.add(
                    EcardTransaction(
                        time = parseTxTime(row.opt("txdate")),
                        amountYuan = amountFen / 100.0,
                        balanceYuan = balanceFen?.let { it / 100.0 },
                        merchant = merName.ifBlank { txName }.ifBlank { summary },
                        type = txName.ifBlank { txCode }
                    )
                )
            }
        }
        val consumed = pageNumber * pageSize + items.size
        return EcardTradePage(items, total, consumed < total)
    }

    /** txdate 可能是秒/毫秒时间戳，也可能是已格式化的字符串。 */
    private fun parseTxTime(raw: Any?): String = when (raw) {
        is Number -> {
            val v = raw.toLong()
            val ms = if (v > 10_000_000_000L) v else v * 1000
            runCatching {
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(java.util.Date(ms))
            }.getOrDefault("")
        }
        is String -> raw.trim()
        else -> ""
    }

    private fun optLongFlexible(obj: JSONObject, key: String): Long {
        val raw = obj.opt(key)
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.replace(",", "").trim().toDoubleOrNull()?.toLong() ?: 0L
            else -> 0L
        }
    }

    private fun optLongFlexibleOrNull(obj: JSONObject, key: String): Long? {
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.replace(",", "").trim().toDoubleOrNull()?.toLong()
            else -> null
        }
    }

    private fun extractCookie(setCookies: List<String>, name: String): String {
        var latest = ""
        for (header in setCookies) {
            val pair = header.substringBefore(';').trim()
            if (pair.startsWith("$name=")) {
                val value = pair.substringAfter("$name=").trim()
                if (value.isNotBlank() && !value.equals("deleteMe", true)) latest = value
            }
        }
        return latest
    }

    /** 调试用：查询公共字典（acctype / tradetype / dept 等），返回原始 JSON 文本。 */
    internal fun probeCommon(names: String): String {
        if (webportalCookie.isBlank()) return "no-session"
        return runCatching {
            // 注意：queryCommon 不加密，直接传明文 JSON（与前端一致）
            val body = JSONObject().put("names", names).toString()
            postJson("/business/queryCommon", body, throwAuthOnFail = false).toString()
        }.getOrElse { "ERR:${it.javaClass.simpleName}:${it.message}" }
    }

    /** 调试用：用已登录会话抓 /index 的 HTML。 */
    internal fun fetchIndexHtml(): String = runCatching {
        val builder = Request.Builder()
            .url("$BASE_URL/index")
            .header("User-Agent", USER_AGENT)
            .get()
        val cookie = webportalCookie
        if (cookie.isNotBlank() && cookie != WEBVPN_MANAGED_COOKIE) {
            builder.header("Cookie", "webportal=$cookie")
        }
        client.newCall(builder.build()).execute().use { it.body?.string().orEmpty() }
    }.getOrDefault("")

    /** 调试用：返回一条流水的原始 JSON，确认字段全貌。 */
    internal fun probeRawTransaction(idserial: String): String = runCatching {
        val body = JSONObject().apply {
            put("starttime", "2026-08-01")
            put("endtime", "2026-11-30")
            put("tradetype", "-1")
            put("datetype", "1")
            put("pageNumber", 0)
            put("pageSize", 1)
            put("idserial", idserial.trim())
        }.toString()
        val root = postJson("/business/thirdQuerSelfTrade", body, throwAuthOnFail = false)
        root.optJSONObject("resultData")?.optJSONArray("rows")?.optJSONObject(0)?.toString()
            ?: root.toString()
    }.getOrElse { "ERR:${it.javaClass.simpleName}:${it.message}" }

    /** 服务端错误码 → 用户可读文案。 */
    fun mapErrorMessage(codeOrMsg: String): String {
        val raw = codeOrMsg.trim()
        return when (raw.uppercase(Locale.ROOT)) {
            "CORE20003", "WEB10001" -> "校园卡密码错误（默认身份证后六位，有字母用 1 代替）"
            "CORE20004", "WEB20001", "WEB20002" -> "未找到该学工号对应的校园卡账户"
            "CORE21120" -> "登录失败次数过多，请稍后再试"
            "WEB10003" -> "初始密码禁用登录，请先在企业微信或圈存机修改卡密码"
            "CORE20005" -> "校园卡账户状态异常"
            "CORE50006" -> "该校园卡已销户"
            "CORE50009" -> "该校园卡已预销户"
            "WEB20004" -> "校园卡会话已过期，请重新登录"
            "WEB20005" -> "请求签名校验失败，请重试"
            "WEB20003", "CORE20107" -> "请求参数校验失败"
            "CORE20131" -> "未查询到相关信息"
            else -> raw.ifBlank { "校园卡请求失败，请稍后重试" }
        }
    }
}

