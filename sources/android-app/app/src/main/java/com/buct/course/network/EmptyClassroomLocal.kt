package com.buct.course.network

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 本地全校课表快照中的一个课程占用片段。 */
data class LocalEmptyClassroomSlot(
    val day: Int,
    val startPeriod: Int,
    val endPeriod: Int,
    val weeks: List<Int>,
    val course: String,
    val teacher: String,
    val className: String
) {
    fun covers(week: Int, day: Int, period: Int): Boolean =
        this.day == day && period in startPeriod..endPeriod && week in weeks
}

data class LocalEmptyClassroom(
    val name: String,
    val building: String,
    val floor: String,
    val slots: List<LocalEmptyClassroomSlot>
) {
    fun statusAt(week: Int, day: Int, period: Int): LocalEmptyClassroomStatus {
        val entries = slots.filter { it.covers(week, day, period) }
            .distinctBy { it.teacher.trim() to it.course }
        if (entries.isEmpty()) {
            return LocalEmptyClassroomStatus(LocalRoomState.FREE, emptyList())
        }
        // 同一位老师的多条记录视为同一门课，不标冲突；只有不同老师同时占用才冲突。
        val owners = entries.map { entry ->
            entry.teacher.trim().ifBlank { "course:${entry.course}|class:${entry.className}" }
        }.distinct()
        val state = if (owners.size <= 1) LocalRoomState.CLASS else LocalRoomState.CONFLICT
        return LocalEmptyClassroomStatus(state, entries)
    }
}

enum class LocalRoomState { FREE, CLASS, CONFLICT }

data class LocalEmptyClassroomStatus(
    val state: LocalRoomState,
    val entries: List<LocalEmptyClassroomSlot>
)

data class LocalEmptyClassroomBuilding(
    val name: String,
    val rooms: List<LocalEmptyClassroom>
)

data class LocalEmptyClassroomData(
    val semester: String,
    val source: String,
    val updatedAt: String = "",
    val buildings: List<LocalEmptyClassroomBuilding>
) {
    val roomCount: Int get() = buildings.sumOf { it.rooms.size }
}

/**
 * 读取随 APK 打包的全校课表快照，并优先使用本科生教务 N219933 更新过的本地缓存。
 *
 * 数据来自本科生教务“全校课表查询”，只用于无法登录本科生教务系统
 * （研究生、断网）时查询空教室；不包含体育场馆、网络课程与临时活动。
 */
object EmptyClassroomLocal {
    const val ASSET_NAME = "empty_classrooms_2026_2027_1.json"

    @Volatile
    private var cachedAsset: LocalEmptyClassroomData? = null

    @Volatile
    private var cachedAssetSemester: String? = null

    @Volatile
    private var cachedRefresh: LocalEmptyClassroomData? = null

    @Volatile
    private var cachedRefreshSemester: String? = null

    /**
     * @param allowCache 只有能登录本科生教务的账号才读取 N219933 更新缓存；
     * 研究生和未登录状态始终使用 APK 内置的 Excel 全校课表快照。
     */
    suspend fun load(
        context: Context,
        semester: String,
        allowCache: Boolean = false
    ): LocalEmptyClassroomData = withContext(Dispatchers.IO) {
        if (!allowCache) {
            cachedAsset?.takeIf { cachedAssetSemester == semester }?.let { return@withContext it }
            synchronized(this) {
                cachedAsset?.takeIf { cachedAssetSemester == semester }?.let { return@synchronized it }
                val data = parse(assetText(context))
                cachedAsset = data
                cachedAssetSemester = semester
                data
            }
        } else {
            cachedRefresh?.takeIf { cachedRefreshSemester == semester }?.let { return@withContext it }
            synchronized(this) {
                cachedRefresh?.takeIf { cachedRefreshSemester == semester }?.let { return@synchronized it }
                val cacheFile = cacheFile(context, semester)
                val data = if (cacheFile.exists() && cacheFile.length() > 0) {
                    runCatching { parse(cacheFile.readText(Charsets.UTF_8)) }.getOrNull()
                } else {
                    null
                } ?: parse(assetText(context))
                cachedRefresh = data
                cachedRefreshSemester = semester
                data
            }
        }
    }

    /**
     * 从本科生教务 N219933 拉取当前学期全校课表，覆盖本地缓存。
     * 成功后网格和断网回退都会使用这份最新快照。
     */
    suspend fun refreshFromSchool(
        context: Context,
        school: com.buct.course.model.SchoolConfig,
        semester: String
    ): LocalEmptyClassroomData = withContext(Dispatchers.IO) {
        val snapshot = SchoolTimetableApi.load(school, semester)
        val data = SchoolTimetableParser.parse(snapshot.items, semester)
        if (data.buildings.isEmpty()) {
            throw IllegalStateException("全校课表没有可用教室")
        }
        val file = cacheFile(context, semester)
        val temp = java.io.File(file.parentFile, "${file.name}.tmp")
        temp.writeText(toJson(data), Charsets.UTF_8)
        if (!temp.renameTo(file)) {
            file.writeText(toJson(data), Charsets.UTF_8)
            temp.delete()
        }
        cachedRefresh = data
        cachedRefreshSemester = semester
        data
    }

    private fun assetText(context: Context): String =
        context.applicationContext.assets.open(ASSET_NAME)
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    private fun cacheFile(context: Context, semester: String): java.io.File {
        val safe = semester.replace(Regex("[^0-9A-Za-z._-]"), "_").ifBlank { "current" }
        return java.io.File(context.applicationContext.filesDir, "empty_classrooms_${safe}.json")
    }

    private fun parse(raw: String): LocalEmptyClassroomData {
        val root = JSONObject(raw)
        val buildingArray = root.optJSONArray("buildings") ?: return LocalEmptyClassroomData(
            semester = "",
            source = "",
            updatedAt = "",
            buildings = emptyList()
        )
        val buildings = ArrayList<LocalEmptyClassroomBuilding>(buildingArray.length())
        for (i in 0 until buildingArray.length()) {
            val buildingJson = buildingArray.optJSONObject(i) ?: continue
            val name = buildingJson.optString("name").trim()
            val roomArray = buildingJson.optJSONArray("rooms") ?: continue
            val rooms = ArrayList<LocalEmptyClassroom>(roomArray.length())
            for (r in 0 until roomArray.length()) {
                val roomJson = roomArray.optJSONObject(r) ?: continue
                val roomName = roomJson.optString("name").trim()
                if (roomName.isEmpty()) continue
                val slotArray = roomJson.optJSONArray("slots")
                val slots = ArrayList<LocalEmptyClassroomSlot>(slotArray?.length() ?: 0)
                if (slotArray != null) {
                    for (s in 0 until slotArray.length()) {
                        val slotJson = slotArray.optJSONObject(s) ?: continue
                        val weeksJson = slotJson.optJSONArray("w") ?: continue
                        val weeks = ArrayList<Int>(weeksJson.length())
                        for (w in 0 until weeksJson.length()) {
                            weeks += weeksJson.optInt(w, 0)
                        }
                        slots += LocalEmptyClassroomSlot(
                            day = slotJson.optInt("d", 0),
                            startPeriod = slotJson.optInt("s", 0),
                            endPeriod = slotJson.optInt("e", 0),
                            weeks = weeks,
                            course = slotJson.optString("c").trim(),
                            teacher = slotJson.optString("t").trim(),
                            className = slotJson.optString("n").trim()
                        )
                    }
                }
                rooms += LocalEmptyClassroom(
                    name = roomName,
                    building = name,
                    floor = roomJson.optString("floor").trim(),
                    slots = slots
                )
            }
            buildings += LocalEmptyClassroomBuilding(name = name, rooms = rooms)
        }
        return LocalEmptyClassroomData(
            semester = root.optString("semester").trim(),
            source = root.optString("source").trim(),
            updatedAt = root.optString("updatedAt").ifBlank { root.optString("generatedAt").trim() },
            buildings = buildings
        )
    }

    private fun toJson(data: LocalEmptyClassroomData): String {
        val root = JSONObject()
        root.put("semester", data.semester)
        root.put("source", data.source)
        root.put("updatedAt", data.updatedAt)
        val buildings = org.json.JSONArray()
        data.buildings.forEach { building ->
            val buildingJson = JSONObject()
            buildingJson.put("name", building.name)
            val rooms = org.json.JSONArray()
            building.rooms.forEach { room ->
                val roomJson = JSONObject()
                roomJson.put("name", room.name)
                roomJson.put("floor", room.floor)
                val slots = org.json.JSONArray()
                room.slots.forEach { slot ->
                    val slotJson = JSONObject()
                    slotJson.put("d", slot.day)
                    slotJson.put("s", slot.startPeriod)
                    slotJson.put("e", slot.endPeriod)
                    slotJson.put("w", org.json.JSONArray(slot.weeks))
                    slotJson.put("c", slot.course)
                    slotJson.put("t", slot.teacher)
                    slotJson.put("n", slot.className)
                    slots.put(slotJson)
                }
                roomJson.put("slots", slots)
                rooms.put(roomJson)
            }
            buildingJson.put("rooms", rooms)
            buildings.put(buildingJson)
        }
        root.put("buildings", buildings)
        return root.toString()
    }
}
