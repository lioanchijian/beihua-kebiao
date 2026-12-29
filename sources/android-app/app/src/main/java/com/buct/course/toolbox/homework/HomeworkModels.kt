package com.buct.course.toolbox.homework

/**
 * 本地作业待办。北化在线的作业/测验仍使用 toolbox.theol 下的协议模型，
 * 这里只保存用户自己补录或从班级表格导入的任务。
 */
data class LocalHomeworkTask(
    val id: String,
    val title: String,
    val courseName: String = "",
    val deadlineMillis: Long? = null,
    val completed: Boolean = false,
    val note: String = "",
    val submitWay: String = "",
    val linkUrl: String = "",
    val createdAt: Long = 0L
)

data class HomeworkSnapshot(
    val homeworks: List<com.buct.course.toolbox.theol.TheolHomeworkItem> = emptyList(),
    val tests: List<com.buct.course.toolbox.theol.TheolTestItem> = emptyList(),
    val syncedAt: Long = 0L,
    val failedCourseCount: Int = 0,
    val courseCount: Int = 0,
    val parserVersion: Int = 0,
    val incompleteSources: Boolean = false,
    val completedLids: Set<String> = emptySet(),
    /** 来自北化在线目录的主讲教师。课堂编号在当前账号内唯一，课名不唯一。 */
    val courseTeachers: Map<String, String> = emptyMap(),
    val courseNames: Map<String, String> = emptyMap(),
    val unbuiltLids: Set<String> = emptySet()
) {
    val partial: Boolean get() = failedCourseCount > 0 || incompleteSources

    fun needsRefresh(now: Long = System.currentTimeMillis()): Boolean =
        parserVersion != com.buct.course.toolbox.theol.TheolParser.PARSER_VERSION ||
            syncedAt <= 0 || now - syncedAt !in 0L until (if (partial) 2 else 30) * 60_000L

    val pendingCount: Int get() = homeworks.count { !it.isFinished() }
}

fun com.buct.course.toolbox.theol.TheolHomeworkItem.isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
    deadlineMillis != null && deadlineMillis < nowMillis

fun com.buct.course.toolbox.theol.TheolTestItem.isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
    endTimeMillis != null && endTimeMillis < nowMillis

fun com.buct.course.toolbox.theol.TheolHomeworkItem.isRelevant(nowMillis: Long = System.currentTimeMillis()): Boolean =
    deadlineMillis == null || deadlineMillis >= semesterStartMillis(nowMillis)

fun com.buct.course.toolbox.theol.TheolTestItem.isRelevant(nowMillis: Long = System.currentTimeMillis()): Boolean =
    endTimeMillis == null || endTimeMillis >= semesterStartMillis(nowMillis)

/**
 * 北化秋季学期按 9 月 1 日、春季学期按 2 月 1 日估算。
 * 只用于过滤北化在线返回的历史作业，避免把往年记录混进本学期统计。
 */
fun semesterStartMillis(nowMillis: Long = System.currentTimeMillis()): Long {
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = nowMillis
    val year = cal.get(java.util.Calendar.YEAR)
    val month = cal.get(java.util.Calendar.MONTH)
    val startYear: Int
    val startMonth: Int
    when {
        month >= java.util.Calendar.SEPTEMBER -> {
            startYear = year
            startMonth = java.util.Calendar.SEPTEMBER
        }
        month == java.util.Calendar.JANUARY -> {
            startYear = year - 1
            startMonth = java.util.Calendar.SEPTEMBER
        }
        else -> {
            startYear = year
            startMonth = java.util.Calendar.FEBRUARY
        }
    }
    return java.util.Calendar.getInstance().apply {
        clear()
        set(startYear, startMonth, 1, 0, 0, 0)
    }.timeInMillis
}

fun com.buct.course.toolbox.theol.TheolHomeworkItem.isFinished(): Boolean {
    val text = status + " " + score
    return hasResult ||
        text.contains("已交") ||
        text.contains("已提交") ||
        text.contains("已批阅") ||
        text.contains("已评分") ||
        text.contains("已完成")
}

fun com.buct.course.toolbox.theol.TheolTestItem.isFinished(): Boolean {
    val text = status + " " + hasResult
    return hasResult ||
        text.contains("已交") ||
        text.contains("已提交") ||
        text.contains("已完成") ||
        text.contains("已批阅")
}
