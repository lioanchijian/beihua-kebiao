package com.buct.course.network

import com.buct.course.model.SchoolConfig
data class EmptyClassroom(
    val id: String,
    val code: String,
    val name: String,
    val campus: String,
    val building: String,
    val floor: String,
    val type: String,
    val seats: Int,
    val examSeats: Int
)

data class EmptyClassroomCampus(val id: Int, val label: String)

object EmptyClassroomApi {
    private val fakeRoomPattern = Regex("^北\\d.*")
    val campuses = listOf(
        EmptyClassroomCampus(0, "全部"),
        EmptyClassroomCampus(2, "北区"),
        EmptyClassroomCampus(1, "东区"),
        EmptyClassroomCampus(3, "西区")
    )

    suspend fun load(
        school: SchoolConfig,
        semester: String,
        week: Int,
        day: Int,
        period: Int,
        campusId: Int
    ): List<EmptyClassroom> {
        val params = school.parseSemester(semester)
        val xnm = params.getOrNull(0).orEmpty()
        val xqm = params.getOrNull(1).orEmpty()
        val campusIds = if (campusId == 0) listOf(2, 1, 3) else listOf(campusId)
        val all = campusIds.flatMap { id ->
            fetchOne(school, xnm, xqm, id, week, day, period)
        }
        return all.distinctBy { it.id }
            .sortedWith(
                compareBy<EmptyClassroom>(
                    { campusRank(it.campus) },
                    { buildingRank(it.building) },
                    { it.building.trim() },
                    { it.code }
                )
            )
    }

    private fun campusRank(name: String): Int = when {
        name.contains("北区") -> 0
        name.contains("东区") -> 1
        name.contains("西区") -> 2
        else -> 3
    }

    private fun buildingRank(name: String): Int {
        val value = name.trim()
        return when {
            value.contains("第一教学楼") || value.contains("一教") || value == "教一" -> 0
            value.contains("第二教学楼") || value.contains("二教") || value == "教二" -> 1
            else -> 2
        }
    }

    private suspend fun fetchOne(
        school: SchoolConfig,
        xnm: String,
        xqm: String,
        campusId: Int,
        week: Int,
        day: Int,
        period: Int
    ): List<EmptyClassroom> = parse(academicRows { page ->
        academicBody { callback ->
            CourseApiClient.getInstance().fetchEmptyClassrooms(
                school, xnm, xqm, campusId, week, day, period, page, callback
            )
        }
    })

    internal fun parse(items: org.json.JSONArray): List<EmptyClassroom> {
        val result = ArrayList<EmptyClassroom>(items.length())
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("sfybyy").trim() == "1") continue
            val name = item.optString("cdmc").trim()
            if (name.isEmpty() || name == "null") continue
            val code = item.optString("cdbh").trim()
            val rawBuilding = item.optString("jxlmc").trim().takeUnless { it == "null" }.orEmpty()
            val building = SchoolTimetableParser.northBuilding(name, rawBuilding)
            // 部分真实教室的编号也是北+数字，只排除没有实体楼栋信息的占位场地。
            if (fakeRoomPattern.matches(name) && building.isBlank()) continue
            val id = item.optString("cd_id").trim().takeUnless { it.isBlank() || it == "null" || it == "0" }
                ?: "${item.optString("xqmc")}|$building|$code|$name"
            result += EmptyClassroom(
                id = id,
                code = code,
                name = name,
                campus = item.optString("xqmc").trim(),
                building = building,
                floor = item.optString("lch").trim(),
                type = item.optString("cdlbmc").trim(),
                seats = item.optInt("zws", 0),
                examSeats = item.optInt("kszws1", 0)
            )
        }
        return result
    }
}