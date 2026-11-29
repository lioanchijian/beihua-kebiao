package com.buct.course.widget

/** 把 "HH:mm" 解析成当天分钟数；格式不对返回 null。 */
internal fun parseClockMinutes(rawTime: String): Int? {
    val parts = rawTime.trim().split(':')
    if (parts.size < 2) return null
    val hour = parts[0].trim().toIntOrNull() ?: return null
    val minute = parts[1].trim().toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}