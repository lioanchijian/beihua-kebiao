package com.buct.course.toolbox.homework

import android.content.Context
import com.buct.course.manager.UserManager
import com.buct.course.schedule.ScheduleCacheStore
import com.buct.course.schedule.ScheduleCourseRecord
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.toolbox.theol.TheolCourseInfo
import com.buct.course.toolbox.withToolboxSso
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun scheduledLessons(context: Context, accountKey: String): List<ScheduleCourseRecord> {
    val school = UserManager.getInstance().currentSchool ?: return emptyList()
    return ScheduleCacheStore(context, context.getSharedPreferences("schedule_cache", Context.MODE_PRIVATE))
        .currentCourses(accountKey, school.id)
}

internal suspend fun <T> TheolClient.withSession(
    context: Context, username: String, password: String?, fetch: () -> T
): T = withToolboxSso(context, username, password, ::importSidPortalCookies,
    { ensureSessionActive(forceSso = false) }, ::loginWithCredentials, ::exportSidPortalCookieHeader, fetch)

/** 作业与测验共用当前课表和课程目录。北化在线用会话记住当前课程，须串行切换。 */
class HomeworkRepository(
    private val context: Context,
    private val store: HomeworkStore,
    private val username: String,
    private val password: String?
) {
    private companion object {
        // 工具箱预览和作业页同时刷新时，避免旧批次覆盖新快照。
        val refreshMutex = Mutex()
    }

    suspend fun refresh(
        includeHistory: Boolean = false,
        reuseFresh: Boolean = false,
        onProgress: (String) -> Unit = {},
        onSnapshot: (HomeworkSnapshot) -> Unit = {}
    ): Result<HomeworkSnapshot> = withContext(Dispatchers.IO) {
        val user = UserManager.getInstance()
        val expected = user.sessionState.token
        val requestedAt = System.currentTimeMillis()
        fun checkActive() {
            ensureActive()
            if (!user.sessionState.isCurrent(expected) || expected.accountStorageKey != store.accountKey) {
                throw IOException("登录状态已变更，请重新查询")
            }
        }
        try {
            refreshMutex.withLock {
                checkActive()
                val previous = store.readSnapshot()
                if (!includeHistory && (reuseFresh || previous.syncedAt >= requestedAt) && !previous.needsRefresh()) {
                    return@withLock Result.success(previous)
                }
                val schedule = scheduledLessons(context, store.accountKey)
                val client = TheolClient()
                val snapshot = client.withSession(context, username, password) {
                    val now = System.currentTimeMillis()
                    onProgress("正在读取北化在线待办和课程目录…")
                    val pending = try { client.pendingCourses() } catch (_: IOException) { null }
                    checkActive()
                    val catalog = try {
                        client.fetchLessonCatalog()
                    } catch (e: IOException) {
                        if (pending == null || (pending.first.isEmpty() && pending.second.isEmpty())) throw e
                        TheolClient.LessonCatalog(emptyList(), emptyList(), false)
                    }
                    val byId = catalog.all.associateBy { it.lid }
                    val teachers = previous.courseTeachers + catalog.all.filter { it.teacher.isNotBlank() }
                        .associate { it.lid to it.teacher }
                    val priority = (pending?.first.orEmpty() + pending?.second.orEmpty()).map { byId[it.lid] ?: it }
                    val recent = previous.homeworks.filter { it.isRelevant(now) }.map { it.lid } +
                        previous.tests.filter { it.isRelevant(now) }.map { it.lid }
                    val ordered = TheolCourseIndex(catalog.all).ordered(
                        schedule.map { it.name }, recent.toSet(), catalog.portal, includeHistory
                    )
                    val lessons = (priority + ordered).distinctBy { it.lid }
                    val names = lessons.associate { it.lid to it.courseName }
                    val completed = mutableSetOf<String>()
                    val unbuilt = mutableSetOf<String>()
                    val expectedTasks = priority.mapTo(recent.toMutableSet()) { it.lid }
                    val homeworks = previous.homeworks.associateByTo(linkedMapOf()) { it.lid to it.hwtid }
                    val tests = previous.tests.associateByTo(linkedMapOf()) { it.lid to it.testId }
                    val failed = mutableSetOf<String>()
                    var reads = 0
                    var changed = false
                    fun save(complete: Boolean): HomeworkSnapshot {
                        checkActive()
                        val snapshot = HomeworkSnapshot(
                            homeworks = homeworks.values.toList(),
                            tests = tests.values.toList(),
                            syncedAt = if (complete) System.currentTimeMillis() else previous.syncedAt,
                            failedCourseCount = failed.size,
                            courseCount = lessons.size,
                            incompleteSources = !complete || pending == null || !catalog.fullLoaded,
                            completedLids = completed.toSet(),
                            courseTeachers = teachers,
                            courseNames = if (catalog.fullLoaded) names else previous.courseNames + names,
                            unbuiltLids = unbuilt.toSet(),
                            parserVersion = if (complete) com.buct.course.toolbox.theol.TheolParser.PARSER_VERSION else 0
                        )
                        store.saveSnapshot(snapshot)
                        onSnapshot(snapshot)
                        changed = false
                        return snapshot
                    }
                    fun read(course: TheolCourseInfo, action: () -> Boolean) {
                        checkActive()
                        try {
                            if (action()) changed = true
                            reads++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: TheolClient.CourseNotBuilt) {
                            // 有待办或本学期旧作业时，学校两处信息矛盾，保留已有数据并提示补查。
                            unbuilt.add(course.lid)
                            if (course.lid in expectedTasks) failed.add(course.lid)
                            reads++
                        } catch (_: IOException) {
                            // 一门课的错误页不能清空该课旧作业，也不能中止后续课程。
                            failed.add(course.lid)
                        }
                    }
                    for ((index, course) in lessons.withIndex()) {
                        onProgress("正在同步 ${index + 1}/${lessons.size} · ${course.courseName}")
                        read(course) {
                            val items = client.fetchSingleCatalogCourseHomeworksFast(course, now) { failed.add(course.lid) }
                            for (item in items) homeworks[item.lid to item.hwtid] = item
                            items.isNotEmpty()
                        }
                        read(course) {
                            val items = client.fetchSingleCourseTestsSafe(course)
                            for (item in items) tests[item.lid to item.testId] = item
                            items.isNotEmpty()
                        }
                        if (course.lid !in failed) completed.add(course.lid)
                        if (changed) save(complete = false)
                    }
                    if (reads == 0) throw IOException("未能读取北化在线课程，已保留上次同步的数据")
                    save(complete = true)
                }
                Result.success(snapshot)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
