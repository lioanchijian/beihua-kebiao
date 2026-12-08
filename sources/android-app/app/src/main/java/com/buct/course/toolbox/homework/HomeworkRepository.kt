package com.buct.course.toolbox.homework

import android.content.Context
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolTestItem
import com.buct.course.toolbox.withToolboxSso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 北化在线（course.buct.edu.cn）作业与测验同步。
 *
 * 先拉待办提醒页，命中的课程优先返回；随后串行补齐在修课程目录里的历史作业和测验。
 * 每补齐一部分就落盘，离开页面或网络中断时已拿到的数据不会丢。
 */
class HomeworkRepository(
    private val context: Context,
    private val store: HomeworkStore,
    private val username: String,
    private val password: String?
) {

    suspend fun refresh(
        onProgress: (String) -> Unit = {},
        onSnapshot: (HomeworkSnapshot) -> Unit = {}
    ): Result<HomeworkSnapshot> = withContext(Dispatchers.IO) {
        try {
            val client = TheolClient()
            val snapshot = withToolboxSso(
                context = context,
                username = username,
                password = password,
                importCookies = { client.importCookies("course.buct.edu.cn", it) },
                authenticateWithSso = { client.ensureSessionActive(forceSso = false) },
                loginWithSidCredentials = { user, chars -> client.loginWithCredentials(user, chars) },
                exportCookies = { client.exportCookieHeader("course.buct.edu.cn") }
            ) {
                onProgress("正在读取北化在线待办…")
                val phase = client.fetchPendingPhaseSnapshot(System.currentTimeMillis())
                val previous = store.readSnapshot()
                val homeworks = LinkedHashMap<String, TheolHomeworkItem>()
                val tests = LinkedHashMap<String, TheolTestItem>()
                previous.homeworks.forEach { homeworks[it.hwtid] = it }
                previous.tests.forEach { tests["${it.lid}:${it.testId}"] = it }
                phase.snapshot.homeworks.forEach { homeworks[it.hwtid] = it }
                phase.snapshot.tests.forEach { tests["${it.lid}:${it.testId}"] = it }
                var failed = phase.snapshot.failedCourseCount
                var partial = HomeworkSnapshot(
                    homeworks = homeworks.values.toList(),
                    tests = tests.values.toList(),
                    syncedAt = System.currentTimeMillis(),
                    failedCourseCount = failed,
                    courseCount = phase.snapshot.courses.size
                )
                store.saveSnapshot(partial)
                onSnapshot(partial)

                // 课程目录包含全部历史学期；只补最近 18 门，避免一次刷新发出上百个请求。
                val hwCourses = phase.remainingHwCourses.take(18)
                hwCourses.forEachIndexed { index, course ->
                    onProgress("正在同步作业 ${index + 1}/${hwCourses.size}：${course.courseName}")
                    runCatching {
                        client.fetchSingleCatalogCourseHomeworksFast(course, System.currentTimeMillis())
                    }.onSuccess { items ->
                        items.forEach { homeworks[it.hwtid] = it }
                    }.onFailure { failed++ }
                    partial = partial.copy(
                        homeworks = homeworks.values.toList(),
                        failedCourseCount = failed
                    )
                    store.saveSnapshot(partial)
                    onSnapshot(partial)
                }

                val testCourses = phase.remainingTestCourses.take(12)
                testCourses.forEachIndexed { index, course ->
                    onProgress("正在同步测验 ${index + 1}/${testCourses.size}：${course.courseName}")
                    runCatching {
                        client.fetchSingleCourseTestsSafe(course)
                    }.onSuccess { items ->
                        items.forEach { tests["${it.lid}:${it.testId}"] = it }
                    }.onFailure { failed++ }
                    partial = partial.copy(
                        tests = tests.values.toList(),
                        failedCourseCount = failed
                    )
                    store.saveSnapshot(partial)
                    onSnapshot(partial)
                }

                partial.copy(
                    homeworks = homeworks.values.toList(),
                    tests = tests.values.toList(),
                    syncedAt = System.currentTimeMillis(),
                    failedCourseCount = failed
                ).also { store.saveSnapshot(it) }
            }
            onProgress("同步完成")
            Result.success(snapshot)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
