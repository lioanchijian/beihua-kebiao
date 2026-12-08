package com.buct.course.toolbox.run

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

/**
 * 校园跑（阳光跑）原生数据模型。
 *
 * 协议来自学校体育平台 App（飞翔的蓝蜻蜓 1.4.0）：
 * - 登录：POST /appapi/login.php
 * - 规则：POST /appapi/getRunParam.php
 * - 上传：POST /appapi/uploadRunData.php
 * - 记录：POST /app/api.php?module=sun...stuSelExerciseInfo
 */
data class CampusRunAccount(
    val studentNo: String,
    val studentName: String = "",
    val gender: String = "",
    val college: String = "",
    val userId: String = "",
    val loginToken: String = "",
    val loginTokenExpire: Long = 0L,
    val uploadToken: String = "",
    val uploadTokenExpire: Long = 0L,
    val schoolNo: String = "10010",
    val lastUsedAt: Long = 0L
) {
    val displayName: String
        get() = studentName.ifBlank { studentNo }

    val loginTokenValid: Boolean
        get() = loginToken.isNotBlank() && (loginTokenExpire <= 0L || loginTokenExpire > System.currentTimeMillis() / 1000 + 60)

    fun toJson(): JSONObject = JSONObject().apply {
        put("studentNo", studentNo)
        put("studentName", studentName)
        put("gender", gender)
        put("college", college)
        put("userId", userId)
        put("loginToken", loginToken)
        put("loginTokenExpire", loginTokenExpire)
        put("uploadToken", uploadToken)
        put("uploadTokenExpire", uploadTokenExpire)
        put("schoolNo", schoolNo)
        put("lastUsedAt", lastUsedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): CampusRunAccount = CampusRunAccount(
            studentNo = obj.optString("studentNo"),
            studentName = obj.optString("studentName"),
            gender = obj.optString("gender"),
            college = obj.optString("college"),
            userId = obj.optString("userId"),
            loginToken = obj.optString("loginToken"),
            loginTokenExpire = obj.optLong("loginTokenExpire"),
            uploadToken = obj.optString("uploadToken"),
            uploadTokenExpire = obj.optLong("uploadTokenExpire"),
            schoolNo = obj.optString("schoolNo", "10010"),
            lastUsedAt = obj.optLong("lastUsedAt")
        )
    }
}

data class CampusRunRule(
    val ruleId: String,
    val eventNo: String,
    val eventName: String,
    val attType: String,
    val maleSpeedMin: Double,
    val maleSpeedMax: Double,
    val femaleSpeedMin: Double,
    val femaleSpeedMax: Double,
    val maleMinDistanceMeters: Double,
    val femaleMinDistanceMeters: Double,
    val maxTimesPerDay: Int,
    val startDate: String,
    val endDate: String,
    val startTime: String,
    val endTime: String,
    val weekRange: String,
    val areaId: String,
    val areaName: String = ""
) {
    fun minDistanceMeters(gender: String): Double =
        if (gender.contains("女")) femaleMinDistanceMeters else maleMinDistanceMeters

    fun speedRange(gender: String): Pair<Double, Double> =
        if (gender.contains("女")) femaleSpeedMin to femaleSpeedMax else maleSpeedMin to maleSpeedMax

    val dateRangeText: String
        get() = if (startDate.isBlank() || endDate.isBlank()) "以学校平台为准" else "$startDate 至 $endDate"

    val timeRangeText: String
        get() = if (startTime.isBlank() || endTime.isBlank()) "全天" else "$startTime - $endTime"

    fun toJson(): JSONObject = JSONObject().apply {
        put("ruleId", ruleId)
        put("eventNo", eventNo)
        put("eventName", eventName)
        put("attType", attType)
        put("maleSpeedMin", maleSpeedMin)
        put("maleSpeedMax", maleSpeedMax)
        put("femaleSpeedMin", femaleSpeedMin)
        put("femaleSpeedMax", femaleSpeedMax)
        put("maleMinDistanceMeters", maleMinDistanceMeters)
        put("femaleMinDistanceMeters", femaleMinDistanceMeters)
        put("maxTimesPerDay", maxTimesPerDay)
        put("startDate", startDate)
        put("endDate", endDate)
        put("startTime", startTime)
        put("endTime", endTime)
        put("weekRange", weekRange)
        put("areaId", areaId)
        put("areaName", areaName)
    }

    companion object {
        fun fromJson(obj: JSONObject): CampusRunRule = CampusRunRule(
            ruleId = obj.optString("ruleId"),
            eventNo = obj.optString("eventNo", "802"),
            eventName = obj.optString("eventName", "阳光跑"),
            attType = obj.optString("attType"),
            maleSpeedMin = obj.optDouble("maleSpeedMin", 2.08),
            maleSpeedMax = obj.optDouble("maleSpeedMax", 5.56),
            femaleSpeedMin = obj.optDouble("femaleSpeedMin", 1.85),
            femaleSpeedMax = obj.optDouble("femaleSpeedMax", 5.56),
            maleMinDistanceMeters = obj.optDouble("maleMinDistanceMeters", 2000.0),
            femaleMinDistanceMeters = obj.optDouble("femaleMinDistanceMeters", 1500.0),
            maxTimesPerDay = obj.optInt("maxTimesPerDay", 2),
            startDate = obj.optString("startDate"),
            endDate = obj.optString("endDate"),
            startTime = obj.optString("startTime", "05:30:00"),
            endTime = obj.optString("endTime", "23:30:00"),
            weekRange = obj.optString("weekRange", "1;2;3;4;5;6;0"),
            areaId = obj.optString("areaId"),
            areaName = obj.optString("areaName")
        )

        fun fromApi(obj: JSONObject): CampusRunRule = CampusRunRule(
            ruleId = obj.optString("ruleid"),
            eventNo = obj.optString("eventno", "802"),
            eventName = obj.optString("eventname", "阳光跑"),
            attType = obj.optString("atttype"),
            maleSpeedMin = parseRange(obj.optString("malespeed")).first,
            maleSpeedMax = parseRange(obj.optString("malespeed")).second,
            femaleSpeedMin = parseRange(obj.optString("femalespeed")).first,
            femaleSpeedMax = parseRange(obj.optString("femalespeed")).second,
            maleMinDistanceMeters = obj.optString("maleminlimit").toDoubleOrNull() ?: 2000.0,
            femaleMinDistanceMeters = obj.optString("femaleminlimit").toDoubleOrNull() ?: 1500.0,
            maxTimesPerDay = obj.optString("mxvldtmsperday").toIntOrNull() ?: 2,
            startDate = obj.optString("rulestartdt"),
            endDate = obj.optString("ruleenddt"),
            startTime = obj.optString("starttmstmp"),
            endTime = obj.optString("endtmstmp"),
            weekRange = obj.optString("weekrg", "1;2;3;4;5;6;0"),
            areaId = obj.optString("areaid")
        )

        private fun parseRange(raw: String): Pair<Double, Double> {
            val parts = raw.split("-", limit = 2)
            val min = parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0
            val max = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            return min to max
        }
    }
}

data class CampusRunGatePass(
    val id: Long,
    val machineSn: String,
    val timestampSeconds: Long,
    val timeText: String
)

data class CampusRunGateResult(
    val success: Boolean,
    val passes: List<CampusRunGatePass> = emptyList(),
    val maxId: Long = 0L,
    val message: String = ""
)

data class CampusRunRecord(
    val id: String,
    val beginAtSeconds: Long,
    val endAtSeconds: Long,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val speed: Double,
    val avgSpeed: Double,
    val eventNo: String,
    val dateText: String,
    val durationText: String,
    val statusText: String,
    val serverResponse: String,
    val isSuccess: Boolean
) {
    val distanceKm: Double
        get() = distanceMeters / 1000.0
}

data class CampusRunSnapshot(
    val termLabel: String,
    val currentCount: Int,
    val eventName: String,
    val records: List<CampusRunRecord>
) {
    val validRecords: List<CampusRunRecord>
        get() = records.filter { it.isSuccess }

    val validCount: Int
        get() = validRecords.size

    val totalDistanceMeters: Double
        get() = validRecords.sumOf { it.distanceMeters }

    val latestRecord: CampusRunRecord?
        get() = records.firstOrNull()
}

data class CampusRunPoint(
    val latWgs: Double,
    val lngWgs: Double,
    val latGcj: Double,
    val lngGcj: Double,
    val timestampMs: Long,
    val speedMps: Float,
    val bearing: Float,
    val accuracyM: Float,
    val provider: String,
    val isMock: Boolean,
    val isCountable: Boolean = true
) {
    /** 学校 App 的 pathPoints 单点格式：lat,lng;timestamp;null;null;speed;provider:bearing;accuracy;flag */
    fun toPathSegment(): String {
        if (!isCountable) {
            return "888,888;$timestampMs;null;null;null;null;null;0"
        }
        val flag = if (isCountable) "1" else "0"
        return "$latGcj,$lngGcj;$timestampMs;null;null;$speedMps;$provider:$bearing;$accuracyM;$flag"
    }

    fun toDatalogJson(pointNum: Int): JSONObject = JSONObject().apply {
        put("type", "loc_point")
        put("pointNum", pointNum)
        put("wgsLat", latWgs)
        put("wgsLng", lngWgs)
        put("gcjLat", latGcj)
        put("gcjLng", lngGcj)
        put("isMock", isMock)
        put("accuracyM", accuracyM)
        put("ageMs", 0)
        put("provider", provider)
        put("speed", speedMps)
        put("flag", if (isCountable) 1 else 0)
    }
}

data class CampusRunDraft(
    val account: CampusRunAccount,
    val rule: CampusRunRule,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val points: List<CampusRunPoint>,
    val gatePasses: List<CampusRunGatePass> = emptyList()
) {
    val avgSpeedMps: Double
        get() = if (durationSeconds > 0) distanceMeters / durationSeconds else 0.0

    val faceCount: Int
        get() = gatePasses.size

    val paceSecondsPerKm: Long
        get() = if (distanceMeters > 1.0) (durationSeconds * 1000.0 / distanceMeters).roundToInt().toLong() else 0L

    val beginTimeText: String
        get() = formatTime(startTimeMillis)

    val endTimeText: String
        get() = formatTime(endTimeMillis)

    val lastLocation: String
        get() = points.lastOrNull { it.isCountable }?.let {
            String.format(Locale.US, "%.6f,%.6f", it.latGcj, it.lngGcj)
        } ?: "A"

    fun pathPoints(): String = points.joinToString("@") { it.toPathSegment() }

    fun datalog(): String {
        val lines = ArrayList<String>(points.size + 2)
        lines.add(
            JSONObject().apply {
                put("type", "run_session_start")
                put("t", startTimeMillis)
                put("appversion", "1.2.20")
                put("platform", "android")
                put("schoolno", account.schoolNo)
                put("studentno", account.studentNo)
                put("begintime", beginTimeText)
            }.toString()
        )
        points.forEachIndexed { index, point ->
            lines.add(point.toDatalogJson(index + 1).toString())
        }
        lines.add(
            JSONObject().apply {
                put("type", "run_session_end")
                put("t", endTimeMillis)
                put("pointNum", points.size)
                put("endtime", endTimeText)
                put("distance", distanceMeters / 1000.0)
                put("duration", durationSeconds)
                put("checkpointCount", gatePasses.size)
                put("mocked", false)
            }.toString()
        )
        return lines.joinToString("\n")
    }

    fun datalogGzipBase64(): String {
        return try {
            val raw = datalog().toByteArray(Charsets.UTF_8)
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(raw) }
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    fun toLocalJson(): JSONObject = JSONObject().apply {
        put("studentNo", account.studentNo)
        put("studentName", account.displayName)
        put("startTimeMillis", startTimeMillis)
        put("endTimeMillis", endTimeMillis)
        put("distanceMeters", distanceMeters)
        put("durationSeconds", durationSeconds)
        put("avgSpeedMps", avgSpeedMps)
        put("points", points.size)
    }

    companion object {
        fun formatTime(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))

        fun fromTracker(
            account: CampusRunAccount,
            rule: CampusRunRule,
            startTimeMillis: Long,
            endTimeMillis: Long,
            distanceMeters: Double,
            durationSeconds: Long,
            points: List<CampusRunPoint>,
            gatePasses: List<CampusRunGatePass> = emptyList()
        ): CampusRunDraft = CampusRunDraft(
            account = account,
            rule = rule,
            startTimeMillis = startTimeMillis,
            endTimeMillis = endTimeMillis,
            distanceMeters = distanceMeters,
            durationSeconds = durationSeconds,
            points = points,
            gatePasses = gatePasses
        )
    }
}

data class CampusRunUploadResult(
    val success: Boolean,
    val message: String,
    val recordId: String = ""
)

data class CampusRunLoginResult(
    val success: Boolean,
    val message: String,
    val account: CampusRunAccount? = null
)

/** 记录接口里 history 数据可能以数组或 JSON 字符串出现。 */
internal fun JSONArray.toObjectList(): List<JSONObject> {
    val result = ArrayList<JSONObject>(length())
    for (i in 0 until length()) {
        optJSONObject(i)?.let { result.add(it) }
    }
    return result
}
