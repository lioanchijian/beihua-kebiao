package com.buct.course.network

import com.buct.course.model.SchoolConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** N219933「全校课表查询」返回的一条教学班记录。 */
data class SchoolTimetableItem(
    val courseCode: String,
    val courseName: String,
    val className: String,
    val teacher: String,
    val timeText: String,
    val locationText: String,
    val category: String,
    val nature: String
)

data class SchoolTimetableSnapshot(
    val items: List<SchoolTimetableItem>,
    val totalCount: Int,
    val widgetGuid: String
)

/**
 * 本科生教务 N219933“全校课表查询”数据通道。
 *
 * 页面本身是 jqGrid，先取页面里的 func_widget_guid，再向
 * /design/funcData_cxFuncDataList.html 请求全部教学班记录。
 * 只用于本科生学校；研究生学校没有这个页面。
 */
object SchoolTimetableApi {
    private val expiredHttpCodes = setOf(401, 403, 901)
    private val widgetGuidPattern = Regex("data-func_widget_guid=\"([^\"]+)\"")

    suspend fun load(school: SchoolConfig, semester: String): SchoolTimetableSnapshot {
        val params = school.parseSemester(semester)
        val xnm = params.getOrNull(0).orEmpty()
        val xqm = params.getOrNull(1).orEmpty()
        val page = fetchPage(school)
        val widgetGuid = widgetGuidPattern.find(page)?.groupValues?.getOrNull(1)
            ?: throw SessionExpiredException(901)
        val body = fetchData(school, xnm, xqm, widgetGuid)
        val root = runCatching { JSONObject(body) }
            .getOrElse {
                if (looksLikeLoginPage(body)) throw SessionExpiredException(901)
                throw IOException("全校课表数据不是 JSON")
            }
        val items = root.optJSONArray("items")
            ?: throw if (looksLikeLoginPage(body)) SessionExpiredException(901)
            else IOException("全校课表没有 items 字段")
        val result = ArrayList<SchoolTimetableItem>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val time = item.optString("sksj").trim()
            val location = item.optString("jxdd").trim()
            if (time.isEmpty() || location.isEmpty()) continue
            result += SchoolTimetableItem(
                courseCode = item.optString("kch").trim(),
                courseName = item.optString("kcmc").trim(),
                className = item.optString("jxbmc").trim(),
                teacher = item.optString("rkjs").trim(),
                timeText = time,
                locationText = location,
                category = item.optString("kclb").trim(),
                nature = item.optString("kcxz").trim()
            )
        }
        return SchoolTimetableSnapshot(
            items = result,
            totalCount = root.optInt("totalCount", result.size),
            widgetGuid = widgetGuid
        )
    }

    private suspend fun fetchPage(school: SchoolConfig): String =
        suspendCancellableCoroutine { continuation ->
            CourseApiClient.getInstance().fetchSchoolTimetablePage(school, object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { result ->
                        if (!result.isSuccessful) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    if (result.code in expiredHttpCodes) SessionExpiredException(result.code)
                                    else IOException("HTTP ${result.code}")
                                )
                            }
                            return
                        }
                        val body = result.body?.string().orEmpty()
                        if (continuation.isActive) continuation.resume(body)
                    }
                }
            })
        }

    private suspend fun fetchData(
        school: SchoolConfig,
        xnm: String,
        xqm: String,
        widgetGuid: String
    ): String = suspendCancellableCoroutine { continuation ->
        CourseApiClient.getInstance().fetchSchoolTimetableData(
            school, xnm, xqm, widgetGuid, object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { result ->
                        if (!result.isSuccessful) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    if (result.code in expiredHttpCodes) SessionExpiredException(result.code)
                                    else IOException("HTTP ${result.code}")
                                )
                            }
                            return
                        }
                        val body = result.body?.string().orEmpty()
                        if (continuation.isActive) continuation.resume(body)
                    }
                }
            }
        )
    }

    private fun looksLikeLoginPage(body: String): Boolean {
        if (body.isBlank()) return false
        val lower = body.lowercase()
        val markers = listOf(
            "authserver/login",
            "loginname",
            "统一身份认证",
            "用户登录",
            "请先登录",
            "login_form",
            "caslogin"
        )
        val hasHtml = lower.contains("<html") || lower.contains("<form")
        return hasHtml && markers.any { lower.contains(it) }
    }
}
