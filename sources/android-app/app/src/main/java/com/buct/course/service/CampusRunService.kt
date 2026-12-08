package com.buct.course.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.buct.course.MainActivity
import com.buct.course.R
import com.buct.course.toolbox.run.CampusRunAccount
import com.buct.course.toolbox.run.CampusRunFacePoller
import com.buct.course.toolbox.run.CampusRunRule
import com.buct.course.toolbox.run.CampusRunTracker
import org.json.JSONObject
import java.util.Locale

/**
 * 校园跑前台定位服务。
 *
 * 只做真实 GPS 采集：模拟定位会被拒绝；屏幕锁定后仍继续记录。
 */
class CampusRunService : Service(), LocationListener {

    companion object {
        const val ACTION_START = "com.buct.course.action.CAMPUS_RUN_START"
        const val ACTION_STOP = "com.buct.course.action.CAMPUS_RUN_STOP"
        const val EXTRA_ACCOUNT = "campus_run_account"
        const val EXTRA_RULE = "campus_run_rule"

        private const val CHANNEL_ID = "campus_run_channel"
        private const val NOTIFICATION_ID = 2107

        fun start(context: Context, account: CampusRunAccount, rule: CampusRunRule) {
            val intent = Intent(context, CampusRunService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ACCOUNT, account.toJson().toString())
                putExtra(EXTRA_RULE, rule.toJson().toString())
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CampusRunService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var locationManager: LocationManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var tickCount = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!CampusRunTracker.state.value.running) return
            CampusRunTracker.tick()
            tickCount++
            if (tickCount % 3 == 0) updateNotification()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRun()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val accountJson = intent.getStringExtra(EXTRA_ACCOUNT).orEmpty()
                val ruleJson = intent.getStringExtra(EXTRA_RULE).orEmpty()
                val account = runCatching { CampusRunAccount.fromJson(JSONObject(accountJson)) }.getOrNull()
                val rule = runCatching { CampusRunRule.fromJson(JSONObject(ruleJson)) }.getOrNull()
                if (account == null || rule == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startRun(account, rule)
            }
        }
        return START_NOT_STICKY
    }

    private fun startRun(account: CampusRunAccount, rule: CampusRunRule) {
        if (CampusRunTracker.state.value.running) {
            updateNotification()
            return
        }
        if (!hasLocationPermission()) {
            CampusRunTracker.abort("未授予定位权限，无法开始校园跑")
            stopSelf()
            return
        }
        createChannel()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (e: Exception) {
            CampusRunTracker.abort("定位服务启动失败：${e.message}")
            stopSelf()
            return
        }
        CampusRunTracker.start(account, rule)
        CampusRunFacePoller.start(account, CampusRunTracker.state.value.startedAtMillis)
        acquireWakeLock()
        startLocationUpdates()
        tickCount = 0
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        updateNotification()
    }

    private fun stopRun() {
        stopLocationUpdates()
        CampusRunFacePoller.stop()
        CampusRunTracker.stop()
        handler.removeCallbacks(ticker)
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun startLocationUpdates() {
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: run {
            CampusRunTracker.abort("设备不支持定位服务")
            stopSelf()
            return
        }
        locationManager = manager
        try {
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            var requested = false
            providers.forEach { provider ->
                if (manager.isProviderEnabled(provider)) {
                    @Suppress("DEPRECATION")
                    manager.requestLocationUpdates(provider, 1000L, 0f, this, Looper.getMainLooper())
                    requested = true
                }
            }
            if (!requested) {
                CampusRunTracker.abort("定位服务未开启，请打开 GPS 后重新开始")
                stopSelf()
            }
        } catch (e: SecurityException) {
            CampusRunTracker.abort("定位权限被拒绝：${e.message}")
            stopSelf()
        } catch (e: Exception) {
            CampusRunTracker.abort("定位启动失败：${e.message}")
            stopSelf()
        }
    }

    private fun stopLocationUpdates() {
        runCatching { locationManager?.removeUpdates(this) }
        locationManager = null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BUCT:CampusRun").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "校园跑",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "校园跑 GPS 记录与里程"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val state = CampusRunTracker.state.value
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (state.running) {
            String.format(
                Locale.US,
                "%.2f km · %s · 配速 %s",
                state.distanceKm,
                formatDuration(state.elapsedMs / 1000),
                formatPace(state.paceSecondsPerKm)
            )
        } else {
            "正在准备定位…"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("校园跑进行中")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification() {
        runCatching {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    private fun formatPace(secondsPerKm: Long): String {
        if (secondsPerKm <= 0) return "--'--\""
        return String.format(Locale.US, "%d'%02d\"", secondsPerKm / 60, secondsPerKm % 60)
    }

    override fun onLocationChanged(location: Location) {
        CampusRunTracker.addLocation(location)
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) {
        CampusRunTracker.abort("定位服务被关闭，请重新开始")
    }

    override fun onDestroy() {
        stopLocationUpdates()
        CampusRunFacePoller.stop()
        handler.removeCallbacks(ticker)
        releaseWakeLock()
        if (CampusRunTracker.state.value.running) {
            CampusRunTracker.abort("定位服务已停止")
        }
        super.onDestroy()
    }
}
