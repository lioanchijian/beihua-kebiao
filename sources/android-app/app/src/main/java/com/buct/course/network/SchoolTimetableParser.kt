package com.buct.course.network

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 将 N219933 的教学班记录整理为“教室 × 星期 × 节次 × 周次”的本地索引。
 * 规则与从 Excel 生成内置快照的脚本保持一致。
 */
object SchoolTimetableParser {
    private val timePattern = Regex("""星期([一二三四五六日天])第([0-9,\-]+)节\{([^}]+)\}""")
    private val sportsWords = listOf(
        "体育场", "体育馆", "球场", "田径场", "操场", "活动中心", "食堂",
        "网络课程", "网络授课", "网络直播", "实践"
    )
    private val dayMap = mapOf(
        "一" to 1, "二" to 2, "三" to 3, "四" to 4,
        "五" to 5, "六" to 6, "日" to 7, "天" to 7
    )

    fun parse(items: List<SchoolTimetableItem>, semester: String): LocalEmptyClassroomData {
        val roomsByBuilding = LinkedHashMap<String, LinkedHashMap<String, MutableList<LocalEmptyClassroomSlot>>>()
        val slotKeys = HashMap<String, MutableSet<String>>()

        items.forEach { item ->
            val times = item.timeText.split(';', '；').map { it.trim() }.filter { it.isNotEmpty() }
            val locations = item.locationText.split(';', '；').map { it.trim() }
                .filter { isRoomLocation(it) }
            if (times.isEmpty() || locations.isEmpty()) return@forEach

            val matches = times.mapNotNull { timePattern.matchEntire(it) }
            if (matches.size != times.size) return@forEach

            val pairs = if (locations.size == times.size) {
                matches.zip(locations)
            } else {
                matches.flatMap { match -> locations.map { match to it } }
            }

            pairs.forEach { (match, location) ->
                val day = dayMap[match.groupValues[1]] ?: return@forEach
                val periods = parsePeriods(match.groupValues[2])
                val weeks = parseWeeks(match.groupValues[3])
                if (periods.isEmpty() || weeks.isEmpty()) return@forEach
                val room = location.replace(Regex("""\s+"""), "")
                val building = buildingOf(room)
                if (building.isBlank()) return@forEach
                periods.forEach { (start, end) ->
                    val slot = LocalEmptyClassroomSlot(
                        day = day,
                        startPeriod = start,
                        endPeriod = end,
                        weeks = weeks,
                        course = item.courseName,
                        teacher = item.teacher,
                        className = item.className
                    )
                    val roomSlots = roomsByBuilding
                        .getOrPut(building) { LinkedHashMap() }
                        .getOrPut(room) { ArrayList() }
                    val key = "$day|$start|$end|${weeks.joinToString(",")}|${item.courseName}|${item.className}"
                    if (slotKeys.getOrPut(room) { HashSet() }.add(key)) {
                        roomSlots += slot
                    }
                }
            }
        }

        val buildings = roomsByBuilding.entries
            .sortedBy { naturalKey(it.key) }
            .map { (buildingName, roomMap) ->
                val rooms = roomMap.entries
                    .sortedBy { naturalKey(it.key) }
                    .map { (roomName, slots) ->
                        LocalEmptyClassroom(
                            name = roomName,
                            building = buildingName,
                            floor = floorOf(roomName),
                            slots = slots.sortedWith(
                                compareBy<LocalEmptyClassroomSlot> { it.day }
                                    .thenBy { it.startPeriod }
                                    .thenBy { it.endPeriod }
                                    .thenBy { it.course }
                            )
                        )
                    }
                LocalEmptyClassroomBuilding(name = buildingName, rooms = rooms)
            }
        return LocalEmptyClassroomData(
            semester = semester,
            source = "本科生教务全校课表",
            updatedAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date()),
            buildings = buildings
        )
    }

    private fun parsePeriods(text: String): List<Pair<Int, Int>> {
        val result = ArrayList<Pair<Int, Int>>()
        text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
            val match = Regex("""^(\d+)(?:-(\d+))?$""").matchEntire(part) ?: return@forEach
            val start = match.groupValues[1].toIntOrNull() ?: return@forEach
            val end = match.groupValues[2].ifBlank { match.groupValues[1] }.toIntOrNull() ?: return@forEach
            if (start in 1..31 && end in 1..31 && start <= end) result += start to end
        }
        return result
    }

    private fun parseWeeks(text: String): List<Int> {
        val weeks = sortedSetOf<Int>()
        text.replace("周", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
            var body = part
            var parity: Int? = null
            if (body.endsWith("(单)")) {
                parity = 1
                body = body.removeSuffix("(单)")
            } else if (body.endsWith("(双)")) {
                parity = 0
                body = body.removeSuffix("(双)")
            }
            val match = Regex("""^(\d+)(?:-(\d+))?$""").matchEntire(body)
                ?: Regex("""^(\d+)-(\d+)$""").matchEntire(body)
            if (match == null) return@forEach
            val start = match.groupValues[1].toIntOrNull() ?: return@forEach
            val end = match.groupValues[2].ifBlank { match.groupValues[1] }.toIntOrNull() ?: return@forEach
            val low = minOf(start, end)
            val high = maxOf(start, end)
            for (week in maxOf(1, low)..minOf(30, high)) {
                if (parity == null || week % 2 == parity) weeks += week
            }
        }
        return weeks.toList()
    }

    private fun isRoomLocation(name: String): Boolean {
        if (name.isBlank()) return false
        if (sportsWords.any { name.contains(it) }) return false
        if (Regex("""^(一教|二教|实验楼)([A-Z]?)(阶)?-""").containsMatchIn(name)) return true
        if (Regex("""^教\d+$""").matches(name)) return true
        if (Regex("""^科\d+$""").matches(name)) return true
        if (name.contains("微机室")) return true
        if (name.startsWith("工程训练中心") && name.any { it.isDigit() }) return true
        return name.startsWith("科技大厦") ||
            name.startsWith("化新楼") ||
            name.startsWith("高精尖大厦") ||
            name.startsWith("图书馆机房") ||
            name.startsWith("语言教学综合实验室")
    }

    private fun buildingOf(name: String): String = when {
        name.startsWith("一教") -> {
            val suffix = name.getOrNull(2)?.takeIf { it == 'A' || it == 'B' }?.toString().orEmpty()
            "一教$suffix"
        }
        name.startsWith("二教") -> {
            val suffix = name.getOrNull(2)?.takeIf { it == 'C' || it == 'D' }?.toString().orEmpty()
            "二教$suffix"
        }
        name.startsWith("实验楼") -> {
            val suffix = name.getOrNull(3)
                ?.takeIf { it == 'A' || it == 'E' || it == 'F' || it == 'G' || it == 'H' }
                ?.toString().orEmpty()
            "实验楼$suffix"
        }
        name.contains("微机室") -> "微机室"
        name.startsWith("教") -> "教"
        name.startsWith("科") -> "科"
        name.startsWith("工程训练中心") -> "工程训练中心"
        name.startsWith("科技大厦") -> "科技大厦"
        name.startsWith("化新楼") -> "化新楼"
        name.startsWith("高精尖大厦") -> "高精尖大厦"
        name.startsWith("图书馆") -> "图书馆"
        name.startsWith("语言教学") -> "语言教学"
        else -> name.substringBefore('-')
    }

    private fun floorOf(name: String): String {
        val tail = name.substringAfterLast('-', name)
        return Regex("""\d""").find(tail)?.value
            ?: Regex("""\d""").find(name)?.value
            ?: ""
    }

    private fun naturalKey(value: String): String =
        Regex("""\d+""").replace(value) { it.value.padStart(6, '0') } + "|" + value
}
