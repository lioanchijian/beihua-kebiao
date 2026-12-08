package com.buct.course.toolbox.homework

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 班级任务表导入：支持老师发的 .xlsx / .csv / .tsv。
 * 只识别最常见的三列（课程、任务/作业内容、截止时间），其余列忽略。
 */
object HomeworkTableImporter {

    private val dateFormats = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm",
        "yyyy.MM.dd HH:mm",
        "yyyy-MM-dd",
        "yyyy/MM/dd",
        "M月d日 HH:mm",
        "M月d日"
    )

    fun parse(bytes: ByteArray, fileName: String): List<LocalHomeworkTask> {
        val sheets = runCatching { XlsxSheetReader.readBytes(bytes, fileName) }.getOrDefault(emptyList())
        val result = mutableListOf<LocalHomeworkTask>()
        val seen = mutableSetOf<String>()
        for (sheet in sheets) {
            var courseCol = -1
            var titleCol = -1
            var deadlineCol = -1
            var noteCol = -1
            for (row in sheet.rows) {
                val cells = row.map { it.trim().removePrefix("\uFEFF") }
                val joined = cells.joinToString("|")
                if (courseCol < 0) {
                    val c = cells.indexOfFirst { it.contains("课程") || it.equals("科目", true) }
                    val t = cells.indexOfFirst {
                        it.contains("任务") || it.contains("作业") || it.contains("内容") || it.contains("事项")
                    }
                    val d = cells.indexOfFirst {
                        it.contains("截止") || it.contains("DDL", true) || it.contains("时间") || it.contains("日期")
                    }
                    if (c >= 0 && t >= 0 && d >= 0 && d != c && d != t) {
                        courseCol = c
                        titleCol = t
                        deadlineCol = d
                        noteCol = cells.indexOfFirst { it.contains("备注") || it.contains("说明") }
                        continue
                    }
                }
                if (courseCol < 0 || titleCol < 0 || deadlineCol < 0) continue
                if (cells.all { it.isBlank() }) continue
                val course = cells.getOrNull(courseCol).orEmpty().trim()
                val title = cells.getOrNull(titleCol).orEmpty().trim()
                if (title.isBlank()) continue
                if (joined.contains("单击可访问") || joined.contains("点击可访问")) continue
                val deadlineText = cells.getOrNull(deadlineCol).orEmpty().trim()
                val deadline = parseDeadline(deadlineText)
                val note = cells.getOrNull(noteCol).orEmpty().trim()
                val key = "$course|$title|${deadline ?: deadlineText}"
                if (!seen.add(key)) continue
                result.add(
                    LocalHomeworkTask(
                        id = java.util.UUID.randomUUID().toString(),
                        title = title,
                        courseName = course,
                        deadlineMillis = deadline,
                        note = note,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return result
    }

    private fun parseDeadline(raw: String): Long? {
        if (raw.isBlank()) return null
        val text = raw
            .replace("年", "-")
            .replace("月", "-")
            .replace("日", " ")
            .replace("时", ":")
            .replace("分", "")
            .replace(Regex("\\s+"), " ")
            .trim()
        for (pattern in dateFormats) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.CHINA).apply { isLenient = true }.parse(text)
            }.getOrNull()
            if (parsed != null) return parsed.time
        }
        val serial = text.toDoubleOrNull()
        if (serial != null && serial > 20000 && serial < 80000) {
            // Excel 日期序列号（1899-12-30 为 0）
            val calendar = Calendar.getInstance().apply {
                timeInMillis = 0L
                set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
                add(Calendar.DAY_OF_YEAR, serial.toInt())
            }
            return calendar.timeInMillis
        }
        return null
    }
}
