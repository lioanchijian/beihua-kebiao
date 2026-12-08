package com.buct.course.toolbox.tygl

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * 飞翔的红蜻蜓（健康云 DragonFly）只读客户端。
 *
 * 学校编号 10010，云端绑定接口返回学校 API 基址、uid token 和 H5 入口。
 * 这里只读取跑步成绩摘要，不实现任何跑步数据上传，避免伪造锻炼记录。
 */
class HongQingTingClient {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    data class Summary(
        val schoolNo: String = "10010",
        val apiBase: String = "",
        val h5Url: String = "",
        val score: Double? = null,
        val rawMessage: String = "",
        val note: String = "",
        val lastRunAtSeconds: Long? = null
    )

    fun fetchSummary(studentId: String): Summary {
        val normalizedId = studentId.trim()
        if (normalizedId.isBlank()) throw IOException("缺少学号，无法读取红蜻蜓")
        val bound = bind(normalizedId)
        val body = gzip("{'studentno':'$normalizedId','uid':'${bound.token}'}")
        val request = Request.Builder()
            .url(bound.apiBase.trimEnd('/') + "/Api/webserver/getRunDataSummary")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", UA)
            .post(RequestBody.create("application/x-www-form-urlencoded".toMediaType(), body))
            .build()
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("红蜻蜓成绩接口 HTTP ${response.code}")
            }
            val root = runCatching { JSONObject(text) }
                .getOrElse { throw IOException("红蜻蜓成绩接口返回异常") }
            if (root.optString("r") != "1") {
                throw IOException(root.optString("m").ifBlank { "红蜻蜓成绩读取失败" })
            }
            val raw = root.optString("m", "")
            val normalized = raw.replace("\r\n", "\n").trim()
            val scoreText = Regex("^\\s*(-?\\d+(?:\\.\\d+)?)").find(normalized)?.groupValues?.get(1)
            val note = normalized.replaceFirst(Regex("^\\s*-?\\d+(?:\\.\\d+)?"), "").trim()
            return Summary(
                schoolNo = bound.schoolNo,
                apiBase = bound.apiBase,
                h5Url = bound.h5Url,
                score = scoreText?.toDoubleOrNull(),
                rawMessage = raw,
                note = note,
                lastRunAtSeconds = root.optLong("lasttime", 0L).takeIf { it > 0L }
            )
        }
    }

    private data class Bound(
        val schoolNo: String,
        val apiBase: String,
        val token: String,
        val h5Url: String
    )

    private fun bind(studentId: String): Bound {
        val form = FormBody.Builder()
            .add("name", "['bangdingschool','10010','$studentId','']")
            .build()
        val request = Request.Builder()
            .url(CLOUD_BIND_URL)
            .header("User-Agent", UA)
            .post(form)
            .build()
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty().trim()
            if (!response.isSuccessful || !text.startsWith("success,")) {
                throw IOException(text.ifBlank { "红蜻蜓账号绑定失败" })
            }
            val fields = text.split(',')
            if (fields.size < 4) throw IOException("红蜻蜓绑定信息不完整")
            val apiBase = fields[1].trim()
            val token = fields[2].trim()
            val h5Url = fields[3].trim()
            if (apiBase.isBlank() || token.isBlank()) throw IOException("红蜻蜓 token 为空")
            return Bound("10010", apiBase, token, h5Url)
        }
    }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    companion object {
        private const val CLOUD_BIND_URL = "http://quantiwang.cn:8012/cloud/DflyServer"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }
}
