package com.buct.course.network

import java.io.IOException

/**
 * 教务侧判定为「未登录 / 会话失效」时抛出。
 *
 * 触发来源：
 * - HTTP 401 / 403
 * - 正方接口 200 但返回体带 `code=901`（未登录）之类的业务码
 * - 200 但返回的是一张登录页 HTML（被网关拦截重定向）
 *
 * 与 [IOException] 的区别在于 UI 可据此给出「更新登录状态」按钮，而不是提示「查询失败」。
 */
class SessionExpiredException(
    val code: Int,
    message: String? = null
) : IOException(message ?: "登录状态已失效（HTTP $code）") {

    /** 业务码（901 等）或 HTTP 状态码，仅用于文案与日志。 */
    val statusCode: Int get() = code
}

/** 教务可能返回 200 登录表单、业务错误码，或非标准 HTTP 901。 */
fun isAcademicLoginResponse(code: Int, body: String): Boolean {
    if (code == 401 || code == 403 || code == 901) return true
    val text = body.trimStart().removePrefix("\uFEFF").trimStart()
    if (text.startsWith("{") && text.length <= 16384) {
        val obj = runCatching { org.json.JSONObject(text) }.getOrNull() ?: return false
        return listOf("code", "status").any { obj.optString(it).trim() in setOf("401", "403", "901", "notLogin", "sessionExpired") } ||
            obj.optBoolean("notLogin") || obj.optBoolean("sessionExpired") ||
            listOf("msg", "message").any { obj.optString(it).trim() in setOf("未登录", "请先登录", "登录已过期") }
    }
    if (!text.startsWith("<")) return false
    // 正方的业务页面有时也带公共登录脚本，避免仅因脚本中的 URL 或文案触发反复登录。
    val hasForm = listOf("login_form", "caslogin", "name=\"yhm\"", "name='yhm'", "id=\"pwd\"",
        "id='pwd'", "login-page-flowkey", "authserver/login", "name=\"password\"").any { text.contains(it, true) }
    val loginPage = hasForm || text.contains("slogin.html", true) ||
        text.contains("<title>统一身份认证") || text.contains("<title>用户登录") ||
        (text.length <= 4096 && listOf("用户登录", "请先登录", "登 录", "notLogin").any { text.contains(it, true) })
    return loginPage && com.buct.course.utils.CourseParser.parseStudentName(text).isNullOrBlank()
}
