package com.buct.course.network

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/** 正方课表始终按用户选中的学期取数，学期编码与成绩、空教室共用 SchoolConfig。 */
internal suspend fun academicSchedule(school: com.buct.course.model.SchoolConfig, semester: String): String {
    val (year, term) = school.parseSemester(semester)
    return academicBody { CourseApiClient.getInstance().fetchSchedule(school, "xnm=$year&xqm=$term", it) }
}

internal suspend fun academicBody(start: (Callback) -> Call): String = withTimeout(65_000L) {
    suspendCancellableCoroutine { continuation ->
        val call = start(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        val text = it.body?.string().orEmpty()
                        if (isAcademicLoginResponse(it.code, text)) throw SessionExpiredException(it.code.takeIf { n -> n != 200 } ?: 901)
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        text
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
        continuation.invokeOnCancellation { call.cancel() }
    }
}

/** 正方会限制 showCount，以原始条数而非筛选后的空闲数判断是否还有下一页。 */
internal suspend fun academicRows(fetch: suspend (Int) -> String): JSONArray = withContext(Dispatchers.Default) {
    val rows = JSONArray()
    var previous: String? = null
    for (page in 1..100) {
        val root = JSONObject(fetch(page))
        val items = root.optJSONArray("items") ?: throw IOException("教务未返回列表")
        if (!root.optBoolean("success", true) || root.optString("code") !in setOf("", "0", "200"))
            throw IOException("教务查询未成功")
        val total = root.optInt("totalCount", -1)
        val pages = root.optInt("totalPage", root.optInt("totalPages", -1))
        val fingerprint = if (page > 1 || total > items.length() || pages > 1) items.toString() else null
        if (page > 1 && (items.length() == 0 || fingerprint == previous))
            throw IOException("教务分页不完整，请重试")
        previous = fingerprint
        for (i in 0 until items.length()) rows.put(items.getJSONObject(i))
        if ((total >= 0 && rows.length() >= total) || (total < 0 && page >= pages)) return@withContext rows
        if (items.length() == 0) throw IOException("教务分页不完整，请重试")
    }
    throw IOException("教务分页异常，请稍后重试")
}
