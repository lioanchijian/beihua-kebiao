package com.buct.course.network

import com.buct.course.manager.SessionToken
import com.buct.course.model.Course
import com.buct.course.model.CourseFilter
import com.buct.course.model.SchoolConfig
import com.buct.course.utils.CourseNameKit
import com.buct.course.utils.CourseParser
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback

/** 只读查询。列表、筛选和展开均使用同一次 Index 返回的分类，换账号或刷新时可取消。 */
internal class BuctCourseQueries(
    private val school: SchoolConfig,
    private val session: SessionToken
) {
    private val api = CourseApiClient.getInstance()

    private suspend fun query(request: (Callback) -> Call): String =
        academicBody { callback -> api.runWithSession(session) { request(callback) } }

    suspend fun index(): String = query { api.fetchCourseParams(school, it) }

    suspend fun display(index: Map<String, String>, tab: CourseTabParam): Map<String, String> {
        val html = query {
            api.fetchCourseDisplayParamsWithKey(school, tab.xkkzId, tab.kklxdm, tab.njdmId,
                tab.zyhId, CourseNameKit.detectXkkzKey(index), it)
        }
        return CourseParser.parseCourseParams(html).ifEmpty { throw IOException("教务未返回选课分类参数") }
    }

    suspend fun page(
        index: Map<String, String>,
        tab: CourseTabParam,
        display: Map<String, String>,
        start: Int,
        end: Int,
        filter: CourseFilter? = null
    ): List<Course> {
        val params = BuctCourseCatalog.parameters(index, display, tab)
        val fields = BuctCourseCatalog.listForm(params, start, end)
        val form = BuctCourseCatalog.encode(fields)
        val conditions = filter?.toPostParams().orEmpty()
        val body = if (conditions.isEmpty()) form else "$conditions&$form"
        val json = query { api.fetchAvailableCourses(school, body, it) }.trim()
        if (!json.startsWith("[") && !json.startsWith("{")) throw IOException("教务未返回课程列表")
        return try {
            CourseParser.parseCoursePage(json, params, display).onEach {
                it.kklxdm = tab.kklxdm
                it.catalogTabName = tab.title
            }
        } catch (_: org.json.JSONException) {
            throw IOException("教务返回的课程列表不完整")
        }
    }

    suspend fun details(
        index: Map<String, String>,
        tab: CourseTabParam,
        classes: List<Course>
    ): List<Course> = withContext(Dispatchers.IO) {
        val first = classes.first()
        require(classes.all { tab.matches(it) && it.courseId == first.courseId })
        val params = BuctCourseCatalog.parameters(index, first.completeParams, tab)
        val body = BuctCourseCatalog.encode(BuctCourseCatalog.detailForm(first, params))
        val json = query { api.fetchCourseSelectionDetails(school, body, it) }
        BuctCourseCatalog.details(classes, json)
    }

    suspend fun courses(
        index: Map<String, String>,
        tabs: List<CourseTabParam>,
        filter: CourseFilter? = null,
        onPage: suspend (List<Course>) -> Unit
    ): Set<String> = withContext(Dispatchers.IO) {
        val displays = mutableMapOf<CourseTabParam, Map<String, String>>()
        readCoursePages(tabs, onPage) { tab, start, end ->
            val display = displays.getOrPut(tab) { display(index, tab) }
            retryPage { page(index, tab, display, start, end, filter) }
        }
    }

    private suspend fun retryPage(fetch: suspend () -> List<Course>): List<Course> {
        repeat(3) {
            try {
                return fetch()
            } catch (e: SessionExpiredException) {
                throw e
            } catch (_: IOException) {
                delay(2_000L)
            }
        }
        return fetch()
    }
}

/** 各分类先各读一页，再依次翻页。保持串行请求；只交付新增行，避免覆盖已经展开的详情。 */
internal suspend fun readCoursePages(
    tabs: List<CourseTabParam>,
    onPage: suspend (List<Course>) -> Unit,
    fetch: suspend (CourseTabParam, Int, Int) -> List<Course>
): Set<String> {
    val failed = mutableSetOf<String>()
    val pending = tabs.associateWith { mutableSetOf<List<String>>() }.toMutableMap()
    var start = 1
    while (pending.isNotEmpty()) {
        val cursor = pending.iterator()
        while (cursor.hasNext()) {
            currentCoroutineContext().ensureActive()
            val (tab, seen) = cursor.next()
            val rows = try {
                fetch(tab, start, start + 9)
            } catch (e: SessionExpiredException) {
                throw e
            } catch (_: IOException) {
                failed += tab.title
                cursor.remove()
                continue
            }
            val fresh = rows.filter { seen.add(listOf(it.courseId, it.classId, it.doJxbId, it.jxbmc)) }
            if (fresh.isEmpty()) cursor.remove() else onPage(fresh)
        }
        start += 10
    }
    return failed
}
