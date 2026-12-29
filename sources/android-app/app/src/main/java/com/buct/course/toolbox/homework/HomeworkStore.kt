package com.buct.course.toolbox.homework

import android.content.Context
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolTestItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * 作业页缓存：北化在线快照 + 本地待办，按账号分文件保存。
 * 失败时保留旧快照，避免一次网络异常把已有列表清空。
 */
class HomeworkStore(context: Context, internal val accountKey: String) {
    private val prefs = context.getSharedPreferences(
        "homework_${accountKey.ifBlank { "default" }.replace(Regex("[^A-Za-z0-9_.-]"), "_")}",
        Context.MODE_PRIVATE
    )

    fun readSnapshot(): HomeworkSnapshot {
        val raw = prefs.getString(KEY_SNAPSHOT, null) ?: return HomeworkSnapshot()
        return runCatching {
            val root = JSONObject(raw)
            HomeworkSnapshot(
                homeworks = root.optJSONArray("homeworks").toHomeworkList(),
                tests = root.optJSONArray("tests").toTestList(),
                syncedAt = root.optLong("syncedAt", 0L),
                failedCourseCount = root.optInt("failedCourseCount", 0),
                courseCount = root.optInt("courseCount", 0),
                parserVersion = root.optInt("parserVersion", 0),
                incompleteSources = root.optBoolean("incompleteSources", false),
                completedLids = root.lids("completedLids"),
                unbuiltLids = root.lids("unbuiltLids"),
                courseTeachers = root.stringMap("courseTeachers"),
                courseNames = root.stringMap("courseNames")
            )
        }.getOrDefault(HomeworkSnapshot())
    }

    private fun JSONObject.lids(key: String): Set<String> = optJSONArray(key)?.let { ids ->
        (0 until ids.length()).map { ids.optString(it) }.filter { it.isNotBlank() }.toSet()
    }.orEmpty()

    private fun JSONObject.stringMap(key: String): Map<String, String> = optJSONObject(key)?.let { entries ->
        entries.keys().asSequence().associateWith { entries.optString(it) }
    }.orEmpty()

    fun saveSnapshot(snapshot: HomeworkSnapshot) {
        val root = JSONObject().apply {
            put("homeworks", JSONArray().apply { snapshot.homeworks.forEach { put(it.toJson()) } })
            put("tests", JSONArray().apply { snapshot.tests.forEach { put(it.toJson()) } })
            put("syncedAt", snapshot.syncedAt)
            put("failedCourseCount", snapshot.failedCourseCount)
            put("courseCount", snapshot.courseCount)
            put("parserVersion", snapshot.parserVersion)
            put("incompleteSources", snapshot.incompleteSources)
            put("completedLids", JSONArray(snapshot.completedLids.toList()))
            put("unbuiltLids", JSONArray(snapshot.unbuiltLids.toList()))
            put("courseTeachers", JSONObject(snapshot.courseTeachers))
            put("courseNames", JSONObject(snapshot.courseNames))
        }
        prefs.edit().putString(KEY_SNAPSHOT, root.toString()).apply()
    }

    fun readTasks(): List<LocalHomeworkTask> {
        val raw = prefs.getString(KEY_TASKS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    add(
                        LocalHomeworkTask(
                            id = o.optString("id"),
                            title = o.optString("title"),
                            courseName = o.optString("courseName"),
                            deadlineMillis = if (o.has("deadlineMillis") && !o.isNull("deadlineMillis")) o.optLong("deadlineMillis") else null,
                            completed = o.optBoolean("completed", false),
                            note = o.optString("note"),
                            submitWay = o.optString("submitWay"),
                            linkUrl = o.optString("linkUrl"),
                            createdAt = o.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveTasks(tasks: List<LocalHomeworkTask>) {
        val array = JSONArray().apply {
            tasks.forEach { task ->
                put(JSONObject().apply {
                    put("id", task.id)
                    put("title", task.title)
                    put("courseName", task.courseName)
                    if (task.deadlineMillis != null) put("deadlineMillis", task.deadlineMillis)
                    put("completed", task.completed)
                    put("note", task.note)
                    put("submitWay", task.submitWay)
                    put("linkUrl", task.linkUrl)
                    put("createdAt", task.createdAt)
                })
            }
        }
        prefs.edit().putString(KEY_TASKS, array.toString()).apply()
    }

    /** 用户手动静音的课程名：只影响“待交/未完成”提示，不影响“全部作业”查看。 */
    fun readMutedCourses(): Set<String> =
        prefs.getStringSet(KEY_MUTED_COURSES, emptySet())?.toSet().orEmpty()

    fun saveMutedCourses(courses: Set<String>) {
        prefs.edit()
            .putStringSet(KEY_MUTED_COURSES, courses.map { it.trim() }.filter { it.isNotBlank() }.toSet())
            .apply()
    }

    private fun JSONArray?.toHomeworkList(): List<TheolHomeworkItem> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (i in 0 until length()) {
                val o = optJSONObject(i) ?: continue
                add(
                    TheolHomeworkItem(
                        hwtid = o.optString("hwtid"),
                        lid = o.optString("lid"),
                        courseName = o.optString("courseName"),
                        title = o.optString("title"),
                        deadline = o.optString("deadline"),
                        deadlineMillis = if (o.has("deadlineMillis") && !o.isNull("deadlineMillis")) o.optLong("deadlineMillis") else null,
                        score = o.optString("score"),
                        publisher = o.optString("publisher"),
                        canSubmit = o.optBoolean("canSubmit"),
                        hasResult = o.optBoolean("hasResult"),
                        isGroup = o.optBoolean("isGroup"),
                        status = o.optString("status"),
                        detailHref = o.optString("detailHref"),
                        submitHref = o.optString("submitHref"),
                        resultHref = o.optString("resultHref")
                    )
                )
            }
        }
    }

    private fun JSONArray?.toTestList(): List<TheolTestItem> {
        if (this == null) return emptyList()
        return buildList(length()) {
            for (i in 0 until length()) {
                val o = optJSONObject(i) ?: continue
                add(
                    TheolTestItem(
                        testId = o.optString("testId"),
                        lid = o.optString("lid"),
                        courseName = o.optString("courseName"),
                        title = o.optString("title"),
                        startTime = o.optString("startTime"),
                        endTime = o.optString("endTime"),
                        endTimeMillis = if (o.has("endTimeMillis") && !o.isNull("endTimeMillis")) o.optLong("endTimeMillis") else null,
                        duration = o.optString("duration"),
                        allowedAttempts = o.optString("allowedAttempts"),
                        canStart = o.optBoolean("canStart"),
                        hasResult = o.optBoolean("hasResult"),
                        status = o.optString("status"),
                        testUrl = o.optString("testUrl"),
                        resultHref = o.optString("resultHref")
                    )
                )
            }
        }
    }

    private fun TheolHomeworkItem.toJson(): JSONObject = JSONObject().apply {
        put("hwtid", hwtid)
        put("lid", lid)
        put("courseName", courseName)
        put("title", title)
        put("deadline", deadline)
        if (deadlineMillis != null) put("deadlineMillis", deadlineMillis)
        put("score", score)
        put("publisher", publisher)
        put("canSubmit", canSubmit)
        put("hasResult", hasResult)
        put("isGroup", isGroup)
        put("status", status)
        put("detailHref", detailHref)
        put("submitHref", submitHref)
        put("resultHref", resultHref)
    }

    private fun TheolTestItem.toJson(): JSONObject = JSONObject().apply {
        put("testId", testId)
        put("lid", lid)
        put("courseName", courseName)
        put("title", title)
        put("startTime", startTime)
        put("endTime", endTime)
        if (endTimeMillis != null) put("endTimeMillis", endTimeMillis)
        put("duration", duration)
        put("allowedAttempts", allowedAttempts)
        put("canStart", canStart)
        put("hasResult", hasResult)
        put("status", status)
        put("testUrl", testUrl)
        put("resultHref", resultHref)
    }

    private companion object {
        const val KEY_SNAPSHOT = "snapshot.v1"
        const val KEY_TASKS = "local_tasks.v1"
        const val KEY_MUTED_COURSES = "muted_courses.v2"
    }
}
