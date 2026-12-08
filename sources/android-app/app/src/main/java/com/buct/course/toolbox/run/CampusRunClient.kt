package com.buct.course.toolbox.run

import android.os.Build
import com.buct.course.login.BuctDns
import com.buct.course.login.BuctTlsTrustManager
import com.buct.course.login.MatchingMemoryCookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 校园跑原生 HTTP 客户端。
 *
 * 认证、规则和上传协议均按学校体育平台 App（飞翔的蓝蜻蜓 1.4.0）还原：
 * - 登录接口 /appapi/login.php，字段 schoolno/subtype/studentno/pwd/machineno/...
 * - 规则接口 /appapi/getRunParam.php
 * - 上传接口 /appapi/uploadRunData.php，HmacSHA256 签名
 * - 记录接口 /app/api.php 的 stuSelExerciseInfo
 */
class CampusRunClient {

    companion object {
        const val BASE = "https://tygl.buct.edu.cn"
        const val SCHOOL_NO = "10010"
        private const val APP_VERSION = "1.2.20"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 14; V2362A) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/140.0.0.0 Mobile Safari/537.36"

        fun hmacSha256Hex(key: String, message: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val bytes = mac.doFinal(message.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }

    private val cookieJar = MatchingMemoryCookieJar()
    private val appClient: OkHttpClient by lazy {
        val trust = BuctTlsTrustManager()
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .sslSocketFactory(trust.sslSocketFactory(), trust)
            .dns(BuctDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val h5CookieJar = MatchingMemoryCookieJar()
    private val h5Client: OkHttpClient by lazy {
        val trust = BuctTlsTrustManager()
        OkHttpClient.Builder()
            .cookieJar(h5CookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .sslSocketFactory(trust.sslSocketFactory(), trust)
            .dns(BuctDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun login(studentNo: String, password: String): CampusRunLoginResult {
        val no = studentNo.trim()
        if (no.length < 4) return CampusRunLoginResult(false, "请输入正确的学号")
        val pwd = password.ifBlank { "123456" }
        val nowSeconds = System.currentTimeMillis() / 1000
        val form = FormBody.Builder()
            .add("schoolno", SCHOOL_NO)
            .add("subtype", "student")
            .add("studentno", no)
            .add("pwd", pwd)
            .add("machineno", "${Build.MODEL}_android_$nowSeconds")
            .add("phonebrand", Build.BRAND.orEmpty())
            .add("phonemodel", Build.MODEL.orEmpty())
            .add("systype", "android")
            .add("sysrelease", Build.VERSION.RELEASE.orEmpty())
            .add("appversion", APP_VERSION)
            .build()
        val request = Request.Builder()
            .url("$BASE/appapi/login.php")
            .header("User-Agent", UA)
            .header("Accept", "application/json, text/plain, */*")
            .post(form)
            .build()
        return runCatching {
            appClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use CampusRunLoginResult(false, "登录失败：HTTP ${response.code}")
                }
                val root = JSONObject(body)
                if (root.optInt("code", -1) != 0) {
                    return@use CampusRunLoginResult(false, root.optString("msg", "登录失败"))
                }
                val data = root.optJSONObject("data")
                    ?: return@use CampusRunLoginResult(false, "登录成功但未返回账号信息")
                val account = CampusRunAccount(
                    studentNo = data.optString("studentno", no),
                    studentName = data.optString("studentname"),
                    gender = data.optString("studentsex"),
                    college = data.optString("college"),
                    userId = data.optString("userid"),
                    loginToken = data.optString("login_token"),
                    loginTokenExpire = data.optLong("login_token_expire"),
                    uploadToken = data.optString("upload_token"),
                    uploadTokenExpire = data.optLong("upload_token_expire"),
                    schoolNo = data.optString("schoolno", SCHOOL_NO),
                    lastUsedAt = System.currentTimeMillis()
                )
                if (account.loginToken.isBlank()) {
                    CampusRunLoginResult(false, "登录成功但未拿到登录令牌")
                } else {
                    CampusRunLoginResult(true, "登录成功", account)
                }
            }
        }.getOrElse { CampusRunLoginResult(false, it.message ?: "登录失败") }
    }

    fun refreshUploadToken(account: CampusRunAccount): CampusRunAccount {
        if (account.uploadToken.isNotBlank() &&
            (account.uploadTokenExpire <= 0L || account.uploadTokenExpire > System.currentTimeMillis() / 1000 + 120)
        ) {
            return account
        }
        if (!account.loginTokenValid) {
            throw IllegalStateException("登录已过期，请重新登录该学号")
        }
        val form = FormBody.Builder()
            .add("login_token", account.loginToken)
            .add("schoolno", account.schoolNo.ifBlank { SCHOOL_NO })
            .build()
        val request = Request.Builder()
            .url("$BASE/appapi/getUploadToken.php")
            .header("User-Agent", UA)
            .post(form)
            .build()
        return appClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("获取上传凭证失败：HTTP ${response.code}")
            val root = JSONObject(body)
            if (root.optInt("code", -1) != 0) {
                throw IllegalStateException(root.optString("msg", "获取上传凭证失败"))
            }
            val data = root.optJSONObject("data") ?: throw IllegalStateException("上传凭证返回为空")
            val token = data.optString("upload_token")
            if (token.isBlank()) throw IllegalStateException("上传凭证为空，请重新登录")
            account.copy(
                uploadToken = token,
                uploadTokenExpire = data.optLong("upload_token_expire"),
                userId = data.optString("userid", account.userId),
                lastUsedAt = System.currentTimeMillis()
            )
        }
    }

    fun fetchRunParam(account: CampusRunAccount): CampusRunRule {
        val form = FormBody.Builder()
            .add("schoolno", account.schoolNo.ifBlank { SCHOOL_NO })
            .add("studentno", account.studentNo)
            .build()
        val request = Request.Builder()
            .url("$BASE/appapi/getRunParam.php")
            .header("User-Agent", UA)
            .post(form)
            .build()
        return appClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("跑步规则加载失败：HTTP ${response.code}")
            val root = JSONObject(body)
            if (root.optInt("code", -1) != 0) {
                throw IllegalStateException(root.optString("msg", "跑步规则加载失败"))
            }
            val array = root.optJSONArray("data") ?: JSONArray()
            val first = array.optJSONObject(0) ?: throw IllegalStateException("当前没有可用的阳光跑规则")
            CampusRunRule.fromApi(first)
        }
    }

    /**
     * 记录接口属于 H5 会话，和 appapi 登录不是同一个 PHPSESSID。
     * 先走 /app/indexApp.php 的免密会话（学校 App 读取记录时也是这套），再查记录。
     */
    fun fetchRecords(account: CampusRunAccount): CampusRunSnapshot {
        ensureH5Session(account)
        val request = Request.Builder()
            .url("$BASE/app/api.php?module=sun&file=api_sun&title=stuExerciseRecord&action=stuSelExerciseInfo&isAjax=1")
            .header("User-Agent", UA)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", BASE)
            .header("Referer", "$BASE/app/h5_menu.php")
            .post(
                FormBody.Builder()
                    .add("studentNo", account.studentNo)
                    .add("eventno", "-1")
                    .build()
            )
            .build()
        return h5Client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("跑步记录加载失败：HTTP ${response.code}")
            if (body.isBlank() || body.trimStart().startsWith("<")) {
                throw IllegalStateException("跑步记录会话失效，请刷新重试")
            }
            val root = JSONObject(body)
            if (root.optInt("status", root.optInt("statuss", 0)) != 1) {
                throw IllegalStateException(root.optString("msg", root.optString("msgs", "跑步记录加载失败")))
            }
            parseSnapshot(root, account)
        }
    }

    private fun ensureH5Session(account: CampusRunAccount) {
        // 每次记录查询都重新建立 H5 会话，避免旧 PHPSESSID 被服务端复用后返回登录页 HTML。
        h5CookieJar.clear()
        val nowSeconds = System.currentTimeMillis() / 1000
        val form = FormBody.Builder()
            .add("schoolno", account.schoolNo.ifBlank { SCHOOL_NO })
            .add("userno", account.studentNo)
            .add("role", "3")
            .add("uuid", UUID.randomUUID().toString())
            .add("requesttime", nowSeconds.toString())
            .add("usersystem", "1")
            .build()
        val request = Request.Builder()
            .url("$BASE/app/indexApp.php")
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Origin", BASE)
            .header("Referer", "$BASE/app/")
            .post(form)
            .build()
        h5Client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("记录会话建立失败：HTTP ${response.code}")
            response.body?.close()
        }
    }

    private fun parseSnapshot(root: JSONObject, account: CampusRunAccount): CampusRunSnapshot {
        val current = root.optJSONArray("stuSemesterDataCurrent")?.optJSONObject(0)
            ?: root.optJSONObject("stuSemesterDataCurrent")
        val termYear = current?.optString("year").orEmpty()
        val term = current?.optString("term").orEmpty()
        val termLabel = when {
            termYear.isNotBlank() && term.isNotBlank() -> "$termYear 第${term}学期"
            termYear.isNotBlank() -> termYear
            else -> "当前学期"
        }
        val currentCount = parseCount(current?.optString("result")).let { parsed ->
            if (parsed > 0) parsed else parseCountFromCountArray(root.optJSONArray("stuExerciseCount"))
        }
        val eventName = current?.optString("eventname").orEmpty().ifBlank { "阳光跑" }
        val records = ArrayList<CampusRunRecord>()
        val array = root.optJSONArray("stuApprunData") ?: JSONArray()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val distance = obj.optString("distance").toDoubleOrNull()
                ?: obj.optDouble("distance", 0.0)
            val duration = obj.optString("usetime").toLongOrNull()
                ?: obj.optLong("usetime", 0L)
            val serverResponse = obj.optString("servresp")
            val status = obj.optString("status")
            val success = serverResponse == "success" && status == "3" && distance > 0
            val begin = obj.optString("bdate").toLongOrNull() ?: 0L
            val end = obj.optString("date").toLongOrNull() ?: 0L
            records.add(
                CampusRunRecord(
                    id = obj.optString("id"),
                    beginAtSeconds = begin,
                    endAtSeconds = end,
                    distanceMeters = distance,
                    durationSeconds = duration,
                    speed = obj.optString("speed").toDoubleOrNull() ?: 0.0,
                    avgSpeed = obj.optString("avgspeed").toDoubleOrNull() ?: 0.0,
                    eventNo = obj.optString("eventno"),
                    dateText = obj.optString("dates").ifBlank {
                        if (begin > 0) CampusRunDraft.formatTime(begin * 1000) else ""
                    },
                    durationText = obj.optString("usetime_fmt"),
                    statusText = serverResponse.ifBlank { obj.optString("cost") }.ifBlank { "未知" },
                    serverResponse = serverResponse,
                    isSuccess = success
                )
            )
        }
        return CampusRunSnapshot(
            termLabel = termLabel,
            currentCount = currentCount,
            eventName = eventName,
            records = records
        )
    }

    private fun parseCount(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        return Regex("""-?\d+(\.\d+)?""").find(raw)?.value?.toDoubleOrNull()?.toInt() ?: 0
    }

    private fun parseCountFromCountArray(array: JSONArray?): Int {
        if (array == null) return 0
        var total = 0.0
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (obj.optString("unit") != "app") continue
            total += obj.optString("sum").toDoubleOrNull() ?: 0.0
        }
        return total.toInt()
    }

    fun notifyRunStart(account: CampusRunAccount): Boolean {
        val url = "$BASE/appapi/airun.php?jy=zxld823824&sno=${account.schoolNo.ifBlank { SCHOOL_NO }}" +
            "&location=A&stuno=${account.studentNo}&op=start"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .get()
            .build()
        return runCatching {
            appClient.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        }.getOrDefault(false)
    }

    /**
     * 拉取本次跑步开始后的刷脸闸机记录。
     * 学校 App 原协议：GET /appapi/getAttrec.php?xh=学号&stt=开始秒&maxid=上一条id
     * 返回 list[{id, machinesn, ts}]，ts 为 epoch 秒。
     */
    fun fetchGatePasses(
        account: CampusRunAccount,
        startSeconds: Long,
        maxId: Long
    ): CampusRunGateResult {
        val since = if (startSeconds > 0L) startSeconds else System.currentTimeMillis() / 1000
        val url = "$BASE/appapi/getAttrec.php?xh=${account.studentNo}&stt=$since&maxid=$maxId"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        return runCatching {
            appClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use CampusRunGateResult(false, message = "闸机记录 HTTP ${response.code}")
                }
                val root = JSONObject(body)
                if (root.optInt("code", -1) != 1) {
                    val msg = root.optString("msg").ifBlank { "闸机记录暂不可用" }
                    return@use CampusRunGateResult(false, message = msg)
                }
                val list = root.optJSONArray("list") ?: JSONArray()
                val passes = ArrayList<CampusRunGatePass>(list.length())
                var newest = maxId
                for (i in 0 until list.length()) {
                    val obj = list.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "0").toLongOrNull() ?: 0L
                    if (id <= maxId) continue
                    val ts = obj.optString("ts", "0").toLongOrNull() ?: 0L
                    val machine = obj.optString("machinesn").trim()
                    if (id > newest) newest = id
                    val timeText = if (ts > 0L) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ts * 1000L))
                    } else {
                        "--:--:--"
                    }
                    passes.add(
                        CampusRunGatePass(
                            id = id,
                            machineSn = machine.ifBlank { "未知闸机" },
                            timestampSeconds = ts,
                            timeText = timeText
                        )
                    )
                }
                CampusRunGateResult(
                    success = true,
                    passes = passes,
                    maxId = newest
                )
            }
        }.getOrElse {
            CampusRunGateResult(false, message = it.message ?: "闸机记录请求失败")
        }
    }

    fun uploadRun(account: CampusRunAccount, draft: CampusRunDraft): CampusRunUploadResult {
        var working = account
        repeat(2) { attempt ->
            working = runCatching { refreshUploadToken(working) }.getOrElse {
                return CampusRunUploadResult(false, it.message ?: "获取上传凭证失败")
            }
            val token = working.uploadToken
            val timestamp = System.currentTimeMillis() / 1000
            val beginSeconds = draft.startTimeMillis / 1000
            val endSeconds = draft.endTimeMillis / 1000
            val distanceMeters = draft.distanceMeters
            val speed = if (draft.durationSeconds > 0) distanceMeters / draft.durationSeconds else 0.0
            val sign = hmacSha256Hex(token, "$token$beginSeconds$endSeconds$timestamp")
            val datalog = draft.datalogGzipBase64()
            val builder = FormBody.Builder()
                .add("begintime", beginSeconds.toString())
                .add("endtime", endSeconds.toString())
                .add("uid", working.userId)
                .add("schoolno", working.schoolNo.ifBlank { SCHOOL_NO })
                .add("distance", distanceMeters.toString())
                .add("speed", speed.toString())
                .add("studentno", working.studentNo)
                .add("atttype", "")
                .add("eventno", draft.rule.eventNo)
                .add("location", draft.lastLocation)
                .add("pointstatus", "1")
                .add("usetime", draft.durationSeconds.toString())
                .add("path", "")
                .add("ruleid", draft.rule.ruleId)
                .add("platform", "android")
                .add("appversion", APP_VERSION)
                .add("upload_token", token)
                .add("timestamp", timestamp.toString())
                .add("sign", sign)
            if (datalog.isNotBlank()) {
                builder.add("datalog", datalog)
                builder.add("datalog_enc", "gzip_base64")
            }
            val request = Request.Builder()
                .url("$BASE/appapi/uploadRunData.php")
                .header("User-Agent", UA)
                .post(builder.build())
                .build()
            val result = runCatching {
                appClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@use CampusRunUploadResult(false, "上传失败：HTTP ${response.code}")
                    }
                    val root = JSONObject(body)
                    val code = root.optInt("code", -1)
                    val message = root.optString("msg", if (code == 0) "上传成功" else "上传失败")
                    if (code == 0) {
                        val data = root.optJSONObject("data")
                        val id = data?.optString("id").orEmpty()
                        CampusRunUploadResult(true, message.ifBlank { "上传成功" }, id)
                    } else {
                        CampusRunUploadResult(false, message)
                    }
                }
            }.getOrElse { CampusRunUploadResult(false, it.message ?: "上传失败") }
            if (result.success) return result
            val retryable = result.message.contains("凭证") || result.message.contains("token", true) ||
                result.message.contains("登录", true)
            if (!retryable || attempt == 1) return result
            working = working.copy(uploadToken = "", uploadTokenExpire = 0L)
        }
        return CampusRunUploadResult(false, "上传失败")
    }
}
