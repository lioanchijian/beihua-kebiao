package com.buct.course.toolbox.homework

import android.content.Context
import com.buct.course.schedule.ScheduleCourseRecord
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.toolbox.theol.TheolCourseInfo
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolResourceItem
import com.buct.course.toolbox.theol.TheolTestItem
import com.buct.course.toolbox.withToolboxSso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 当前学期课程 + 北化在线课程资料。课程范围由本地课表决定，
 * 再按课程名匹配北化在线目录，避免把 72 门历史课程全部当成“正在上的课”。
 */
data class TheolCourseCard(
    val scheduleName: String,
    val scheduleTeacher: String = "",
    val lid: String = "",
    val onlineName: String = "",
    val homeworks: List<TheolHomeworkItem> = emptyList(),
    val tests: List<TheolTestItem> = emptyList(),
    val resources: List<TheolResourceItem> = emptyList(),
    val resourceUrl: String = "",
    val error: String = ""
) {
    val pendingCount: Int get() = homeworks.count { !it.isFinished() } + tests.count { !it.isFinished() }
    val matched: Boolean get() = lid.isNotBlank()
}

class TheolCourseRepository(
    private val context: Context,
    private val username: String,
    private val password: String?
) {

    suspend fun load(
        scheduleCourses: List<ScheduleCourseRecord>,
        onProgress: (String) -> Unit = {},
        onCourse: (TheolCourseCard) -> Unit = {}
    ): Result<List<TheolCourseCard>> = withContext(Dispatchers.IO) {
        runCatching {
            val client = TheolClient()
            withToolboxSso(
                context = context,
                username = username,
                password = password,
                importCookies = { client.importCookies("course.buct.edu.cn", it) },
                authenticateWithSso = { client.ensureSessionActive(forceSso = false) },
                loginWithSidCredentials = { user, chars -> client.loginWithCredentials(user, chars) },
                exportCookies = { client.exportCookieHeader("course.buct.edu.cn") }
            ) {
                onProgress("正在读取北化在线课程目录…")
                val catalog = client.fetchAllCatalogCourses()
                    .filter { it.courseName.isNotBlank() && it.lid.isNotBlank() }
                    .distinctBy { it.lid }
                val result = ArrayList<TheolCourseCard>()
                scheduleCourses.forEachIndexed { index, scheduled ->
                    onProgress("正在加载 ${index + 1}/${scheduleCourses.size}：${scheduled.name}")
                    val match = bestMatch(scheduled.name, catalog)
                    val card = if (match == null) {
                        TheolCourseCard(
                            scheduleName = scheduled.name,
                            scheduleTeacher = scheduled.teacher,
                            error = "北化在线没有找到同名课程"
                        )
                    } else {
                        val homeworks = runCatching {
                            client.fetchSingleCatalogCourseHomeworksFast(match, System.currentTimeMillis())
                        }.getOrDefault(emptyList())
                        val tests = runCatching {
                            client.fetchSingleCourseTestsSafe(match)
                        }.getOrDefault(emptyList())
                        val resources = runCatching {
                            client.fetchCourseResources(match.lid, match.courseName)
                        }.getOrNull()
                        TheolCourseCard(
                            scheduleName = scheduled.name,
                            scheduleTeacher = scheduled.teacher,
                            lid = match.lid,
                            onlineName = match.courseName,
                            homeworks = homeworks,
                            tests = tests,
                            resources = resources?.items.orEmpty(),
                            resourceUrl = resources?.currentUrl.orEmpty()
                        )
                    }
                    result += card
                    onCourse(card)
                }
                result
            }
        }
    }

    private fun bestMatch(scheduleName: String, catalog: List<TheolCourseInfo>): TheolCourseInfo? {
        val target = normalizeCourseName(scheduleName)
        if (target.isEmpty()) return null
        val exact = catalog.firstOrNull { normalizeCourseName(it.courseName) == target }
        if (exact != null) return exact
        val contained = catalog.firstOrNull {
            val name = normalizeCourseName(it.courseName)
            name.isNotEmpty() && (name.contains(target) || target.contains(name))
        }
        if (contained != null) return contained
        // 去掉英文/罗马数字后缀再试一次（大学英语IV / 大学英语4 之类）。
        val looseTarget = target.replace(Regex("(i{1,3}|iv|v|vi{0,3}|[0-9]+)$"), "")
        if (looseTarget.isBlank()) return null
        return catalog.firstOrNull {
            val name = normalizeCourseName(it.courseName)
            name.isNotEmpty() && (name.contains(looseTarget) || looseTarget.contains(name))
        }
    }

    private fun normalizeCourseName(value: String): String =
        value.lowercase()
            .replace(Regex("[\\s\\u3000\\-—_（）()【】\\[\\]·.,，。:：]"), "")
}
