package com.buct.course.toolbox.campusnet

import org.json.JSONObject
import java.util.Locale

/**
 * tree.buct.edu.cn/cgi-bin/rad_user_info 的纯函数解析。
 * 不依赖网页登录、不读写 Cookie，也不碰任何平台旧模型。
 */
object CampusNetParser {

    /** 以当前学号为准，只有没有学号时才使用登录名。绝不按部分数字或姓名匹配。 */
    fun belongsTo(username: String, studentId: String, login: String): Boolean {
        fun canonical(value: String) = value.trim().lowercase(Locale.ROOT)
            .removeSuffix("@buct.edu.cn")
        val expected = canonical(studentId.ifBlank { login })
        return expected.isNotBlank() && expected != "null" && canonical(username) == expected
    }

    fun parse(raw: String): CampusNetStatus {
        val root = parseJsonp(raw)
        val error = root.optString("error", "").trim()
        val online = error.equals("ok", ignoreCase = true)
        if (!online) {
            return CampusNetStatus(
                online = false,
                note = if (error.equals("not_online", ignoreCase = true)) "当前网络未认证校园网"
                    else "网关未确认当前设备在线"
            )
        }
        return CampusNetStatus(
            online = true,
            username = root.optString("user_name", "").trim(),
            onlineIp = root.optString("online_ip", "").trim(),
            productsName = root.optString("products_name", "").trim(),
            billingName = root.optString("billing_name", "").trim(),
            sessionBytes = root.optLong("all_bytes", 0L).coerceAtLeast(0L),
            monthBytes = root.optLong("sum_bytes", 0L).coerceAtLeast(0L),
            remainBytes = root.optLong("remain_bytes", 0L).coerceAtLeast(0L),
            durationSeconds = root.optLong("sum_seconds", 0L).coerceAtLeast(0L),
            balanceYuan = root.optDouble("user_balance", Double.NaN).takeIf { it.isFinite() },
            walletYuan = root.optDouble("wallet_balance", Double.NaN).takeIf { it.isFinite() },
            onlineDeviceTotal = root.optInt("online_device_total", 0).coerceAtLeast(0)
        )
    }

    private fun parseJsonp(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        val left = trimmed.indexOf('(')
        val right = trimmed.lastIndexOf(')')
        if (left >= 0 && right > left) {
            return JSONObject(trimmed.substring(left + 1, right).trim())
        }
        throw IllegalArgumentException("校园网网关返回了无法识别的内容")
    }

    fun formatTraffic(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val kb = 1024.0
        val mb = 1024.0 * 1024.0
        val gb = 1024.0 * 1024.0 * 1024.0
        val tb = 1024.0 * 1024.0 * 1024.0 * 1024.0
        val (value, unit) = when {
            bytes >= tb -> bytes / tb to "TB"
            bytes >= gb -> bytes / gb to "GB"
            bytes >= mb -> bytes / mb to "MB"
            bytes >= kb -> bytes / kb to "KB"
            else -> return "$bytes B"
        }
        return String.format(Locale.US, "%.2f %s", value, unit)
    }

    fun formatDuration(seconds: Long): String {
        if (seconds <= 0L) return "0 分钟"
        val totalMinutes = seconds / 60L
        val days = totalMinutes / (24L * 60L)
        val hours = (totalMinutes % (24L * 60L)) / 60L
        val minutes = totalMinutes % 60L
        return when {
            days > 0L -> "${days}天${hours}小时"
            hours > 0L -> "${hours}小时${minutes}分钟"
            else -> "${minutes}分钟"
        }
    }

    fun formatMoney(value: Double?): String =
        value?.let { String.format(Locale.US, "¥ %.2f", it) } ?: "—"
}
