package com.buct.course.schedule

import android.content.Context
import android.content.SharedPreferences
import com.buct.course.academic.AcademicStudyAdapter
import com.buct.course.academic.AcademicStudyBridge
import com.buct.course.academic.AcademicStudyParser
import com.buct.course.academic.AcademicStudyReader
import com.buct.course.academic.AcademicTerm
import com.buct.course.manager.LocalStore
import org.json.JSONArray
import org.json.JSONObject

internal data class CachedSchedule(
    val currentTerm: AcademicTerm,
    val term: AcademicTerm,
    val json: String,
    val fromCache: Boolean,
    /** 教务页面实际开放的学期列表（倒序），为空表示这次没取到目录。 */
    val terms: List<AcademicTerm> = emptyList(),
    /** 本次强制刷新是否真的拉到了不同的课表内容；false 表示教务课表没变。 */
    val remoteChanged: Boolean = true
)

/**
 * 账号 + 学期维度的课表缓存。学期以 termId（如 2026-2027-1）寻址，
 * 因此历史学期和当前学期共用同一套读写逻辑。
 * 数据同时落盘到 App 私有目录文件（filesDir/local_data），关机重启/清理缓存后仍可离线使用。
 */
internal class ScheduleCacheStore(
    private val context: Context,
    private val preferences: SharedPreferences,
    private val calendarTerm: () -> AcademicTerm = { AcademicStudyReader.calendarTerm() }
) {
    private fun prefix(account: String, school: String) = "schedule_${account}_${school}"

    private fun fileKey(account: String, school: String, termId: String) = "${prefix(account, school)}_${termId}.json"

    fun currentTerm(account: String, school: String): AcademicTerm {
        val calendar = calendarTerm()
        val known = runCatching {
            JSONObject(preferences.getString("${prefix(account, school)}_current", null) ?: return@runCatching null)
        }.getOrNull()
        // Resolve the school's term again when the local academic half-year changes.
        // A school can legitimately start later than the calendar fallback.
        return known?.takeIf { it.optString("calendar") == calendar.id }
            ?.optString("term")?.let(AcademicStudyParser::term) ?: calendar
    }

    /** 教务开放的学期目录；从未同步过时回退到「本学年三期」，保证选择器永远有内容。 */
    fun terms(account: String, school: String): List<AcademicTerm> {
        val stored = runCatching {
            val raw = preferences.getString("${prefix(account, school)}_terms", null) ?: return@runCatching emptyList()
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { AcademicStudyParser.term(array.optString(it)) }
        }.getOrNull().orEmpty()
        if (stored.isNotEmpty()) return stored.distinctBy { it.id }.sortedByDescending { it.id }
        // 还没同步到教务目录时，先给「本学年 + 往年 4 个学年」做兜底，保证用户能切到其他学年。
        val calendar = calendarTerm()
        val start = calendar.year
        return (0..4).flatMap { offset ->
            val year = start - offset
            (1..3).map { AcademicTerm("$year-${year + 1}-$it") }
        }.sortedByDescending { it.id }
    }

    private fun saveTerms(account: String, school: String, terms: List<AcademicTerm>) {
        if (terms.isEmpty()) return
        val array = JSONArray()
        terms.distinctBy { it.id }.sortedByDescending { it.id }.forEach { array.put(it.id) }
        preferences.edit().putString("${prefix(account, school)}_terms", array.toString()).apply()
    }

    fun read(account: String, school: String, term: AcademicTerm): String? {
        val base = prefix(account, school)
        val keys = buildList {
            add("${base}_${term.id}")
            if (term.semester in 1..2) add("${base}_${term.year}_${if (term.semester == 1) 3 else 12}")
        }
        val candidates = keys.mapNotNull { key ->
            // 优先读本地文件（离线可用），再回退 prefs
            val fromFile = LocalStore.load(context, fileKey(account, school, term.id))
            val raw = fromFile ?: runCatching { preferences.getString(key, null) }.getOrNull()
            raw?.let { text -> ScheduleJson.parse(text)?.let { text to it } }
        }
        // 曾经出现过“空响应覆盖成本地文件、但 prefs 仍是完整课表”的情况。
        // 两处都有数据时优先返回非空课表，避免空快照把整页课表遮住。
        return candidates.firstOrNull { it.second.isNotEmpty() }?.first
            ?: candidates.firstOrNull()?.first
    }

    fun selected(account: String, school: String, term: AcademicTerm): CachedSchedule? =
        read(account, school, term)?.let { CachedSchedule(currentTerm(account, school), term, it, true, terms(account, school)) }

    /** 该学期上次成功同步的时间戳；null 表示从未同步过。 */
    fun lastSync(account: String, school: String, termId: String): Long? =
        preferences.getLong("${prefix(account, school)}_${termId}_time", 0L).takeIf { it > 0L }

    /** 缓存是否已过期（从未同步 / 超过 [maxAgeMs]）。 */
    fun isStale(account: String, school: String, termId: String, maxAgeMs: Long): Boolean {
        val last = lastSync(account, school, termId) ?: return true
        return System.currentTimeMillis() - last >= maxAgeMs
    }

    suspend fun load(
        account: String,
        school: String,
        term: AcademicTerm,
        forceRefresh: Boolean,
        reader: () -> AcademicStudyAdapter
    ): CachedSchedule {
        if (!forceRefresh) selected(account, school, term)?.let { return it }
        val remote = reader()
        val catalog = remote.catalog()
        saveTerms(account, school, catalog.terms)
        // Existing installations may have data but no persisted current-term metadata yet.
        if (!forceRefresh) read(account, school, term)?.let {
            return CachedSchedule(catalog.currentTerm, term, it, true, catalog.terms)
        }
        val remoteJson = AcademicStudyBridge.scheduleJson(remote.schedule(term))
        val existingJson = read(account, school, term)
        val remoteCourses = ScheduleJson.parse(remoteJson)
        val existingCourses = existingJson?.let { ScheduleJson.parse(it) }
        if (remoteCourses.isNullOrEmpty() && !existingCourses.isNullOrEmpty()) {
            // 教务偶发返回空 kbList（会话半失效/网关空响应）时不能把完整课表冲掉。
            // 保留本地快照，下一次刷新再确认是否真的清空。
            touch(account, school, term.id)
            return CachedSchedule(
                currentTerm = catalog.currentTerm,
                term = term,
                json = existingJson!!,
                fromCache = true,
                terms = catalog.terms,
                remoteChanged = false
            )
        }
        val changed = existingJson == null || !sameSchedule(existingJson, remoteJson)
        if (!changed && existingJson != null) {
            // 教务课表与本地一致：不覆盖本地文件，只更新“最近检查/同步”时间。
            touch(account, school, term.id)
            return CachedSchedule(
                currentTerm = catalog.currentTerm,
                term = term,
                json = existingJson,
                fromCache = true,
                terms = catalog.terms,
                remoteChanged = false
            )
        }
        return CachedSchedule(
            catalog.currentTerm,
            term,
            remoteJson,
            false,
            catalog.terms,
            remoteChanged = true
        )
    }

    /** 判断两份课表 JSON 是否表示同一份课表（忽略行顺序与字段顺序差异）。 */
    private fun sameSchedule(left: String, right: String): Boolean {
        if (left == right) return true
        val a = ScheduleJson.parse(left) ?: return false
        val b = ScheduleJson.parse(right) ?: return false
        fun canonical(list: List<NetworkScheduleCourse>): List<NetworkScheduleCourse> =
            list.sortedWith(compareBy({ it.course.id }, { it.sourceId }))
        return canonical(a) == canonical(b)
    }

    /** 只刷新本地“检查时间”，不写课表内容；用于教务无更新时让本地状态也前进。 */
    fun touch(account: String, school: String, termId: String) {
        preferences.edit()
            .putLong("${prefix(account, school)}_${termId}_time", System.currentTimeMillis())
            .apply()
    }

    fun save(account: String, school: String, schedule: CachedSchedule) {
        val incoming = requireNotNull(ScheduleJson.parse(schedule.json)) { "Invalid timetable must not replace the cache" }
        val base = prefix(account, school)
        val existing = read(account, school, schedule.term)
        val existingCourses = existing?.let { ScheduleJson.parse(it) }
        if (incoming.isEmpty() && !existingCourses.isNullOrEmpty()) {
            // 空响应不是可信的“课表已清空”，保留旧课表，只推进检查时间。
            touch(account, school, schedule.term.id)
            return
        }
        if (existing == null || !sameSchedule(existing, schedule.json)) {
            preferences.edit()
                .putString("${base}_${schedule.term.id}", schedule.json)
                .apply()
            LocalStore.save(context, fileKey(account, school, schedule.term.id), schedule.json)
        }
        // 即使课表没变，也把本地检查时间推进到当前时刻。
        preferences.edit()
            .putLong("${base}_${schedule.term.id}_time", System.currentTimeMillis())
            .putString("${base}_current", JSONObject().put("term", schedule.currentTerm.id)
                .put("calendar", calendarTerm().id).toString())
            .apply()
        saveTerms(account, school, schedule.terms)
    }
}
