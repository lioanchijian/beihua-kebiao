package com.buct.course.academic

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.buct.course.receiver.GrabAlarmReceiver
import com.buct.course.manager.TrackedCourse
import java.util.UUID

class AcademicGrabScheduler(context: Context) {
    private val context = context.applicationContext
    private val alarms = this.context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val prefs = this.context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE)

    fun canScheduleExactly(): Boolean = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    fun schedule(
        account: String, accountStorage: String, triggerAt: Long, policy: GrabRunPolicy,
        parallel: Boolean, tracking: TrackedCourse? = null
    ) {
        require(account.isNotBlank() && accountStorage.isNotBlank()) { "请先登录任务账号" }
        require(triggerAt > System.currentTimeMillis()) { "开始时间必须在当前时间之后" }
        require(policy.intervalMillis in 500..Int.MAX_VALUE.toLong() && policy.maxAttempts in 1..1000)
        check(canScheduleExactly()) { "请先允许应用设置精确闹钟" }
        check(!isScheduled(accountStorage)) { "请先取消已有定时任务" }
        // 用户可以取消后在同一分钟改约另一门课。仅比较时间和模式无法排除上一条已在途的广播。
        val scheduleId = UUID.randomUUID().toString()
        val intent = intent(accountStorage).apply {
            putExtra(GrabAlarmReceiver.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, triggerAt)
            if (tracking != null) GrabAlarmReceiver.putTracking(this, tracking)
            putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_KEY, account)
            putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, accountStorage)
            putExtra(GrabAlarmReceiver.EXTRA_INTERVAL, policy.intervalMillis.toInt())
            putExtra(GrabAlarmReceiver.EXTRA_MAX_RETRY, policy.maxAttempts)
            putExtra(GrabAlarmReceiver.EXTRA_PARALLEL_MODE, parallel)
        }
        val pending = PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        } catch (e: RuntimeException) {
            pending.cancel()
            throw e
        }
        prefs.edit().putBoolean("has_scheduled_task_$accountStorage", true)
            .putString("scheduled_id_$accountStorage", scheduleId)
            .putBoolean("scheduled_tracking_$accountStorage", tracking != null)
            .putLong("scheduled_trigger_$accountStorage", triggerAt).apply()
    }

    // 旧版本本科工作台用账号散列作 requestCode，升级后仍可查看和取消原任务。
    private fun pending(accountStorage: String, legacy: Boolean): PendingIntent? {
        val requestCode = if (legacy) 9999 + (accountStorage.hashCode() and 0x0fffffff) else 0
        val request = intent(accountStorage).apply { if (legacy) data = null }
        return PendingIntent.getBroadcast(context, requestCode, request,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
    }

    fun isScheduled(accountStorage: String): Boolean =
        prefs.getBoolean("has_scheduled_task_$accountStorage", false) &&
            (pending(accountStorage, false) != null || pending(accountStorage, true) != null)

    fun cancel(accountStorage: String) {
        clearState(accountStorage)
        for (legacy in listOf(false, true)) {
            val task = pending(accountStorage, legacy) ?: continue
            alarms.cancel(task)
            task.cancel()
        }
    }

    /** 广播在主线程消费一次。已取消或已替换的任务不能启动，也不能清除新任务。 */
    fun consume(accountStorage: String, request: Intent): Boolean {
        if (accountStorage.isBlank() || request.getStringExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY) != accountStorage) return false
        if (!prefs.getBoolean("has_scheduled_task_$accountStorage", false)) return false
        val scheduleId = prefs.getString("scheduled_id_$accountStorage", null)
        if (scheduleId != request.getStringExtra(GrabAlarmReceiver.EXTRA_SCHEDULE_ID)) return false
        // 1.0.9.26 及以前的队列没有模式标记，也没有在广播中传递触发时间。
        val hasMode = prefs.contains("scheduled_tracking_$accountStorage")
        if (scheduleId != null || hasMode || request.hasExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT)) {
            val at = request.getLongExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, -1)
            if (at <= 0 || at != prefs.getLong("scheduled_trigger_$accountStorage", 0L)) return false
        }
        val tracking = prefs.getBoolean("scheduled_tracking_$accountStorage", false)
        if (request.hasExtra(GrabAlarmReceiver.EXTRA_TRACKING_ID) != tracking) return false
        if (tracking && GrabAlarmReceiver.tracking(request) == null) return false
        clearState(accountStorage)
        return true
    }

    private fun clearState(accountStorage: String) {
        prefs.edit().putBoolean("has_scheduled_task_$accountStorage", false)
            .remove("scheduled_id_$accountStorage")
            .remove("scheduled_trigger_$accountStorage").remove("scheduled_tracking_$accountStorage")
            .remove("scheduled_task_info_$accountStorage").apply()
    }

    private fun intent(accountStorage: String) = Intent(context, GrabAlarmReceiver::class.java).apply {
        action = GrabAlarmReceiver.ACTION_SCHEDULED_GRAB
        data = Uri.Builder().scheme("academic-grab").authority("schedule").appendPath(accountStorage).build()
    }
}
