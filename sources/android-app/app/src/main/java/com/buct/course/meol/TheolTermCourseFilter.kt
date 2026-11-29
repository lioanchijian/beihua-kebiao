package com.buct.course.meol

import android.content.Context
import com.buct.course.manager.UserManager
import com.buct.course.schedule.ScheduleCacheStore
import com.buct.course.schedule.ScheduleJson
import com.buct.one.data.model.TheolCourseInfo

/**
 * 把北化在线返回的「全部在线课程」收窄到「本学期课表里真实在修的课程」。
 *
 * 学校 MEOL 账号里会沉淀多年历史课程（常见 70+ 门），而工具箱和学习页只应该展示
 * 当前学期教务课表里的那十几门。这里统一从持久化课表缓存取课程名，再做一次匹配，
 * 工具箱卡片、北化在线列表都走同一份结果，避免出现「外面 74 门、点进去 11 门」。
 */
object TheolTermCourseFilter {

    @Volatile private var cachedAtMillis: Long = 0L
    @Volatile private var cachedNames: List<String> = emptyList()

    /** 供非 Composable 的布局/摘要代码调用；10 秒内复用同一份课程名，避免反复读文件。 */
    fun currentTermCourseNamesCached(context: Context): List<String> {
        val now = System.currentTimeMillis()
        if (now - cachedAtMillis < 10_000L) return cachedNames
        val names = currentTermCourseNames(context)
        cachedNames = names
        cachedAtMillis = now
        return names
    }

    /** @return 过滤后的课程 + 是否读到了本学期课表。 */
    fun filterCached(context: Context, courses: List<TheolCourseInfo>): Pair<List<TheolCourseInfo>, Boolean> {
        val names = currentTermCourseNamesCached(context)
        return filter(courses, names) to names.isNotEmpty()
    }

    /** 当前学期课表里的课程名；读不到缓存时返回空列表（调用方按“未读到”处理）。 */
    fun currentTermCourseNames(context: Context): List<String> {
        val um = UserManager.getInstance().apply { init(context) }
        val school = um.currentSchool ?: return emptyList()
        val account = um.currentAccountStorageKey
        if (account.isBlank()) return emptyList()
        val store = ScheduleCacheStore(
            context,
            context.getSharedPreferences("schedule_cache", Context.MODE_PRIVATE)
        )
        val term = runCatching { store.currentTerm(account, school.id) }.getOrNull() ?: return emptyList()
        val raw = runCatching { store.read(account, school.id, term) }.getOrNull() ?: return emptyList()
        return runCatching {
            ScheduleJson.parse(raw).orEmpty()
                .map { it.course.name.trim() }
                .filter { it.isNotBlank() }
                .distinct()
        }.getOrDefault(emptyList())
    }

    /**
     * @return 过滤后的课程；[names] 为空（没读到本学期课表）时原样返回，避免把列表清空。
     */
    fun filter(courses: List<TheolCourseInfo>, names: List<String>): List<TheolCourseInfo> {
        if (names.isEmpty() || courses.isEmpty()) return courses
        val matched = MeolCourseMatcher.match(names, courses.map { MeolCourse(it.lid, it.courseName) })
        val lids = matched.matched.mapNotNull { it.meolCourse?.lid }.toSet()
        if (lids.isEmpty()) return courses
        return courses.filter { it.lid in lids }
    }
}
