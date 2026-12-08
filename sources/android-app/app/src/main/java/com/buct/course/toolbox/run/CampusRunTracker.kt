package com.buct.course.toolbox.run

import android.location.Location
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class CampusRunState(
    val running: Boolean = false,
    val account: CampusRunAccount? = null,
    val rule: CampusRunRule? = null,
    val startedAtMillis: Long = 0L,
    val endedAtMillis: Long = 0L,
    val elapsedMs: Long = 0L,
    val distanceMeters: Double = 0.0,
    val currentSpeedMps: Double = 0.0,
    val points: List<CampusRunPoint> = emptyList(),
    val gatePasses: List<CampusRunGatePass> = emptyList(),
    val faceError: String? = null,
    val lastAccuracyM: Float = 0f,
    val lastProvider: String = "",
    val gpsWaiting: Boolean = true,
    val mockWarning: Boolean = false,
    val error: String? = null
) {
    val distanceKm: Double get() = distanceMeters / 1000.0
    val faceCount: Int get() = gatePasses.size
    val paceSecondsPerKm: Long
        get() = if (distanceMeters > 1.0 && elapsedMs > 0) {
            (elapsedMs / 1000.0 * 1000.0 / distanceMeters).toLong()
        } else 0L
}

/**
 * 进程内共享的跑步状态。前台服务负责写入，Compose 页面只读。
 */
object CampusRunTracker {

    private val lock = Any()
    private val _state = MutableStateFlow(CampusRunState())
    val state: StateFlow<CampusRunState> = _state.asStateFlow()

    private var startedElapsedMs: Long = 0L
    private var lastAccepted: CampusRunPoint? = null
    private var lastRawLocation: Location? = null

    fun start(account: CampusRunAccount, rule: CampusRunRule) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            startedElapsedMs = SystemClock.elapsedRealtime()
            lastAccepted = null
            lastRawLocation = null
            _state.value = CampusRunState(
                running = true,
                account = account,
                rule = rule,
                startedAtMillis = now,
                elapsedMs = 0L,
                gpsWaiting = true
            )
        }
    }

    fun tick() {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            _state.value = current.copy(elapsedMs = SystemClock.elapsedRealtime() - startedElapsedMs)
        }
    }

    fun addLocation(location: Location) {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            if (location.isFromMockProvider) {
                _state.value = current.copy(mockWarning = true, error = "检测到模拟定位，本次跑步不会记录")
                return
            }
            if (!location.hasAccuracy()) return
            val accuracy = location.accuracy
            if (accuracy > 80f) {
                _state.value = current.copy(
                    lastAccuracyM = accuracy,
                    lastProvider = location.provider.orEmpty(),
                    gpsWaiting = current.points.isEmpty()
                )
                return
            }
            val time = if (location.time > 0) location.time else System.currentTimeMillis()
            if (time < current.startedAtMillis - 5_000) return
            val lat = location.latitude
            val lng = location.longitude
            if (lat.isNaN() || lng.isNaN() || abs(lat) > 90 || abs(lng) > 180) return
            val gcj = wgs84ToGcj02(lat, lng)
            val previous = lastAccepted
            var countable = true
            var segmentMeters = 0.0
            var segmentSpeed = 0.0
            if (previous != null) {
                val dtSeconds = (time - previous.timestampMs) / 1000.0
                segmentMeters = haversineMeters(previous.latWgs, previous.lngWgs, lat, lng)
                if (dtSeconds <= 0.25) countable = false
                if (segmentMeters < 0.8) countable = false
                if (segmentMeters > 300.0) countable = false
                if (dtSeconds > 0.5) {
                    segmentSpeed = segmentMeters / dtSeconds
                    if (segmentSpeed > 12.0) countable = false
                }
                if (accuracy > 60f) countable = false
            }
            val reportedSpeed = if (location.hasSpeed() && location.speed >= 0f) location.speed else segmentSpeed.toFloat()
            val bearing = if (location.hasBearing()) location.bearing else 0f
            val point = CampusRunPoint(
                latWgs = lat,
                lngWgs = lng,
                latGcj = gcj.first,
                lngGcj = gcj.second,
                timestampMs = time,
                speedMps = reportedSpeed,
                bearing = bearing,
                accuracyM = accuracy,
                provider = location.provider.orEmpty().ifBlank { "gps" },
                isMock = false,
                isCountable = countable
            )
            if (countable) {
                lastAccepted = point
                if (previous != null) {
                    _state.value = current.copy(
                        distanceMeters = current.distanceMeters + segmentMeters,
                        currentSpeedMps = if (reportedSpeed > 0f) reportedSpeed.toDouble() else segmentSpeed,
                        points = current.points + point,
                        lastAccuracyM = accuracy,
                        lastProvider = point.provider,
                        gpsWaiting = false,
                        error = null
                    )
                } else {
                    _state.value = current.copy(
                        points = current.points + point,
                        lastAccuracyM = accuracy,
                        lastProvider = point.provider,
                        gpsWaiting = false,
                        error = null
                    )
                }
            } else {
                // 抖动或跳跃点也写入轨迹日志，但标记 flag=0，不参与里程。
                _state.value = current.copy(
                    points = current.points + point.copy(isCountable = false),
                    lastAccuracyM = accuracy,
                    lastProvider = point.provider,
                    gpsWaiting = current.points.isEmpty()
                )
            }
            lastRawLocation = location
        }
    }

    fun addGatePasses(passes: List<CampusRunGatePass>) {
        if (passes.isEmpty()) return
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            val known = current.gatePasses.mapTo(HashSet()) { it.id }
            val fresh = passes.filter { it.id > 0L && known.add(it.id) }
            if (fresh.isEmpty()) return
            _state.value = current.copy(
                gatePasses = current.gatePasses + fresh,
                faceError = null
            )
        }
    }

    fun setFaceError(message: String?) {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            _state.value = current.copy(faceError = message)
        }
    }

    fun stop() {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            val now = System.currentTimeMillis()
            _state.value = current.copy(
                running = false,
                endedAtMillis = now,
                elapsedMs = SystemClock.elapsedRealtime() - startedElapsedMs
            )
        }
    }

    fun abort(message: String) {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            _state.value = current.copy(
                running = false,
                endedAtMillis = System.currentTimeMillis(),
                elapsedMs = SystemClock.elapsedRealtime() - startedElapsedMs,
                error = message
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            startedElapsedMs = 0L
            lastAccepted = null
            lastRawLocation = null
            _state.value = CampusRunState()
        }
    }

    fun draft(): CampusRunDraft? {
        synchronized(lock) {
            val current = _state.value
            val account = current.account ?: return null
            val rule = current.rule ?: return null
            if (current.startedAtMillis <= 0L) return null
            val end = current.endedAtMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
            val duration = ((end - current.startedAtMillis) / 1000L).coerceAtLeast(0L)
            return CampusRunDraft(
                account = account,
                rule = rule,
                startTimeMillis = current.startedAtMillis,
                endTimeMillis = end,
                distanceMeters = current.distanceMeters,
                durationSeconds = duration,
                points = current.points,
                gatePasses = current.gatePasses
            )
        }
    }

    private fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return r * 2 * Math.atan2(sqrt(a), sqrt(1 - a))
    }

    // WGS84 -> GCJ-02（学校 App 的 pathPoints 使用高德坐标）。
    private fun wgs84ToGcj02(lat: Double, lng: Double): Pair<Double, Double> {
        if (outOfChina(lat, lng)) return lat to lng
        val dLat = transformLat(lng - 105.0, lat - 35.0)
        val dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        val dLatFinal = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        val dLngFinal = (dLng * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return lat + dLatFinal to lng + dLngFinal
    }

    private fun outOfChina(lat: Double, lng: Double): Boolean =
        lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }

    private const val PI = 3.1415926535897932384626
    private const val A = 6378245.0
    private const val EE = 0.00669342162296594323
}
