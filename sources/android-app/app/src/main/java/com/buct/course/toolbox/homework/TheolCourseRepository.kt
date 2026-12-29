package com.buct.course.toolbox.homework

import android.content.Context
import com.buct.course.schedule.ScheduleCourseRecord
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.toolbox.theol.TheolCourseInfo
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolParser
import com.buct.course.toolbox.theol.TheolResourcePage
import com.buct.course.toolbox.theol.TheolTestItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 当前学期课程 + 北化在线课程资料。课程范围由本地课表决定，
 * 再按课程名匹配北化在线目录，避免把历年课程全部当成“正在上的课”。
 */
data class TheolCourseCard(
    val scheduleName: String,
    val scheduleTeacher: String = "",
    val classrooms: List<TheolCourseInfo> = emptyList(),
    val homeworks: List<TheolHomeworkItem> = emptyList(),
    val tests: List<TheolTestItem> = emptyList(),
    val resourcePages: List<TheolResourcePage> = emptyList(),
    val partialCatalog: Boolean = false,
    val cachedOnly: Boolean = false,
    val failures: Map<String, Set<String>> = emptyMap(),
    val unbuiltLids: Set<String> = emptySet(),
    /** 仅在学校目录不完整时保留的课堂，不能用其他课堂的入口代查资料。 */
    val cachedLids: Set<String> = emptySet()
) {
    val resourceCount: Int get() = resourcePages.sumOf { it.items.size }
    val matched: Boolean get() = classrooms.isNotEmpty()
    val unbuilt: Boolean get() = matched && classrooms.all { it.lid in unbuiltLids }
    val failedSections: Set<String> get() = failures.values.flatten().toSet()
    val error: String get() = when {
        partialCatalog -> "课程目录未完整加载，请稍后刷新"
        !matched -> "北化在线没有找到同名课程"
        failedSections.isNotEmpty() -> "${failedSections.joinToString("、")}未能全部读取，请稍后刷新"
        else -> ""
    }

    fun labelFor(lid: String): String {
        val index = classrooms.indexOfFirst { it.lid == lid }
        if (index < 0) return ""
        val teacher = classrooms[index].teacher
        return when {
            teacher.isBlank() -> if (classrooms.size > 1) "课堂 ${index + 1}" else ""
            classrooms.count { it.teacher == teacher } > 1 -> "$teacher · 课堂 ${index + 1}"
            else -> teacher
        }
    }

    /** null 表示全部。已选的课堂消失时不自动切到另一个老师。 */
    fun forClassroom(lid: String?): TheolCourseCard? {
        if (lid == null) return this
        val room = classrooms.firstOrNull { it.lid == lid } ?: return null
        return copy(
            classrooms = listOf(room),
            homeworks = homeworks.filter { it.lid == lid },
            tests = tests.filter { it.lid == lid },
            resourcePages = resourcePages.filter { it.lid == lid },
            failures = failures.filterKeys { it == lid },
            unbuiltLids = unbuiltLids.intersect(setOf(lid)),
            cachedOnly = cachedOnly || lid in cachedLids,
            cachedLids = cachedLids.intersect(setOf(lid))
        )
    }
}

/** 离线和在线使用相同的课表匹配及分班规则。旧快照仍可从已有的作业和测验恢复课堂。 */
internal fun HomeworkSnapshot.courseCards(
    schedule: List<ScheduleCourseRecord>,
    online: List<TheolCourseInfo>? = null,
    partialCatalog: Boolean = false
): List<TheolCourseCard> {
    val cached = if (online != null && !partialCatalog) emptyList() else buildMap {
        putAll(courseNames)
        homeworks.filter { it.isRelevant() }.forEach { putIfAbsent(it.lid, it.courseName) }
        tests.filter { it.isRelevant() }.forEach { putIfAbsent(it.lid, it.courseName) }
    }.map { (lid, name) -> TheolCourseInfo(lid, name, "homework", TheolParser.buildCourseHomeUrl(lid)) }
    // 首页只有部分课堂。完整目录恢复后以它为准，不复活已经删除的课堂。
    val liveIds = online.orEmpty().mapTo(hashSetOf()) { it.lid }
    val index = TheolCourseIndex(online.orEmpty() + cached.filterNot { it.lid in liveIds })
    return schedule.groupBy { it.name.trim() }.mapNotNull { (name, lessons) ->
        val matches = index.matches(name).map { room ->
            if (room.teacher.isNotBlank()) room else room.copy(teacher = courseTeachers[room.lid].orEmpty())
        }
        if (online == null && matches.isEmpty()) return@mapNotNull null
        val ids = matches.mapTo(hashSetOf()) { it.lid }
        TheolCourseCard(
            scheduleName = name,
            scheduleTeacher = lessons.map { it.teacher }.filter { it.isNotBlank() }.distinct().joinToString("、"),
            classrooms = matches,
            homeworks = homeworks.filter { it.lid in ids },
            tests = tests.filter { it.lid in ids },
            unbuiltLids = unbuiltLids.intersect(ids),
            partialCatalog = partialCatalog,
            cachedOnly = online == null || (ids.isNotEmpty() && ids.none { it in liveIds }),
            cachedLids = if (partialCatalog) ids - liveIds else emptySet()
        )
    }
}

class TheolCourseRepository(
    private val context: Context,
    private val username: String,
    private val password: String?
) {

    suspend fun load(
        scheduleCourses: List<ScheduleCourseRecord>,
        reuseFresh: Boolean = false,
        onProgress: (String) -> Unit = {},
        onCourse: (TheolCourseCard) -> Unit = {}
    ): Result<List<TheolCourseCard>> = withContext(Dispatchers.IO) {
        try {
            val client = TheolClient()
            val user = com.buct.course.manager.UserManager.getInstance()
            val session = user.sessionState.token
            val snapshot = HomeworkStore(context, session.accountStorageKey).readSnapshot()
            val cached = if (reuseFresh && !snapshot.needsRefresh()) snapshot.completedLids else emptySet()
            fun checkActive() {
                ensureActive()
                if (!user.sessionState.isCurrent(session)) throw IOException("登录状态已变更，请重新查询")
            }
            val cards = client.withSession(context, username, password) {
                onProgress("正在读取北化在线课程目录…")
                val catalog = client.fetchLessonCatalog()
                val scheduled = snapshot.courseCards(scheduleCourses, catalog.all, partialCatalog = !catalog.fullLoaded)
                scheduled.mapIndexed { i, card ->
                    checkActive()
                    onProgress("正在加载 ${i + 1}/${scheduled.size} · ${card.scheduleName}")
                    val hw = card.homeworks.associateByTo(linkedMapOf()) { it.lid to it.hwtid }
                    val tests = card.tests.associateByTo(linkedMapOf()) { it.lid to it.testId }
                    val pages = mutableListOf<TheolResourcePage>()
                    val failures = linkedMapOf<String, MutableSet<String>>()
                    val unbuilt = card.unbuiltLids.filterTo(mutableSetOf()) { it in cached }
                    fun failed(lid: String, section: String) {
                        failures.getOrPut(lid) { linkedSetOf() }.add(section)
                    }
                    fun read(lid: String, section: String, block: () -> Unit) {
                        checkActive()
                        try {
                            block()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: TheolClient.CourseNotBuilt) {
                            unbuilt.add(lid)
                        } catch (_: IOException) {
                            failed(lid, section)
                        }
                    }
                    for (course in card.classrooms) {
                        val lid = course.lid
                        if (lid in card.cachedLids) {
                            if (lid in card.unbuiltLids) unbuilt.add(lid)
                            continue
                        }
                        if (lid !in cached) read(lid, "作业") {
                            client.fetchSingleCatalogCourseHomeworksFast(course) { failed(lid, "作业") }
                                .forEach { hw[it.lid to it.hwtid] = it }
                        }
                        if (lid !in cached) read(lid, "测验") {
                            client.fetchSingleCourseTestsSafe(course).forEach { tests[it.lid to it.testId] = it }
                        }
                        if (lid !in unbuilt) read(lid, "资料") {
                            pages.add(client.fetchCourseResources(lid, course.courseName))
                        }
                    }
                    checkActive()
                    card.copy(
                        homeworks = hw.values.toList(),
                        tests = tests.values.toList(),
                        resourcePages = pages,
                        failures = failures,
                        unbuiltLids = unbuilt
                    ).also(onCourse)
                }
            }
            Result.success(cards)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
