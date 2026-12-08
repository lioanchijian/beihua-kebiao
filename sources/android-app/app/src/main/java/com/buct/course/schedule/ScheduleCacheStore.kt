package com.buct.course.schedule

import android.content.Context
import android.content.SharedPreferences
import com.buct.course.academic.AcademicStudyAdapter
import com.buct.course.academic.AcademicStudyBridge
import com.buct.course.academic.AcademicStudyParser
import com.buct.course.academic.AcademicStudyReader
import com.buct.course.academic.AcademicTerm
import com.buct.course.manager.LocalStore
import org.json.JSONObject

internal data class CachedSchedule(
    val currentTerm: AcademicTerm,
    val term: AcademicTerm,
    val json: String,
    val fromCache: Boolean
)

/**
 * Account/term data survives login sessions; only an explicit sync bypasses a valid cache.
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

    fun read(account: String, school: String, term: AcademicTerm): String? {
        val base = prefix(account, school)
        val keys = buildList {
            add("${base}_${term.id}")
            if (term.semester in 1..2) add("${base}_${term.year}_${if (term.semester == 1) 3 else 12}")
        }
        return keys.firstNotNullOfOrNull { key ->
            // 优先读本地文件（离线可用），再回退 prefs
            val fromFile = LocalStore.load(context, fileKey(account, school, term.id))
            val raw = fromFile ?: runCatching { preferences.getString(key, null) }.getOrNull()
            raw?.takeIf { ScheduleJson.parse(it) != null }
        }
    }

    fun selected(account: String, school: String, semesterIndex: Int): CachedSchedule? {
        val current = currentTerm(account, school)
        val term = when (semesterIndex) {
            1 -> current.next()
            2 -> current.next().next()
            else -> current
        }
        return selectedTerm(account, school, term)
    }

    /** 按显式学年/学期读取缓存，支持回看历史学年。 */
    fun selectedTerm(account: String, school: String, term: AcademicTerm): CachedSchedule? {
        val current = currentTerm(account, school)
        return read(account, school, term)?.let { CachedSchedule(current, term, it, true) }
    }

    /** 当前学期课表里的课程，用于把北化在线的课程目录和“我正在上的课”对齐。 */
    fun currentCourses(account: String, school: String): List<ScheduleCourseRecord> {
        val term = currentTerm(account, school)
        val json = read(account, school, term) ?: return emptyList()
        return ScheduleJson.parse(json)
            .orEmpty()
            .map { it.course }
            .filter { it.name.isNotBlank() }
            .distinctBy { "${it.name.trim()}|${it.teacher.trim()}" }
    }

    suspend fun load(
        account: String,
        school: String,
        semesterIndex: Int,
        forceRefresh: Boolean,
        reader: () -> AcademicStudyAdapter
    ): CachedSchedule {
        if (!forceRefresh) selected(account, school, semesterIndex)?.let { return it }
        val remote = reader()
        val current = remote.catalog().currentTerm
        val term = when (semesterIndex) {
            1 -> current.next()
            2 -> current.next().next()
            else -> current
        }
        // Existing installations may have data but no persisted current-term metadata yet.
        if (!forceRefresh) read(account, school, term)?.let { return CachedSchedule(current, term, it, true) }
        return CachedSchedule(current, term, AcademicStudyBridge.scheduleJson(remote.schedule(term)), false)
    }

    /** 按显式学年/学期加载，支持历史学年回看。 */
    suspend fun loadTerm(
        account: String,
        school: String,
        term: AcademicTerm,
        forceRefresh: Boolean,
        reader: () -> AcademicStudyAdapter
    ): CachedSchedule {
        if (!forceRefresh) selectedTerm(account, school, term)?.let { return it }
        val remote = reader()
        val current = remote.catalog().currentTerm
        if (!forceRefresh) read(account, school, term)?.let { return CachedSchedule(current, term, it, true) }
        return CachedSchedule(current, term, AcademicStudyBridge.scheduleJson(remote.schedule(term)), false)
    }

    fun save(account: String, school: String, schedule: CachedSchedule) {
        require(ScheduleJson.parse(schedule.json) != null) { "Invalid timetable must not replace the cache" }
        val base = prefix(account, school)
        preferences.edit()
            .putString("${base}_${schedule.term.id}", schedule.json)
            .putLong("${base}_${schedule.term.id}_time", System.currentTimeMillis())
            .putString("${base}_current", JSONObject().put("term", schedule.currentTerm.id)
                .put("calendar", calendarTerm().id).toString())
            .apply()
        // 同步落盘到本地文件
        LocalStore.save(context, fileKey(account, school, schedule.term.id), schedule.json)
    }
}
