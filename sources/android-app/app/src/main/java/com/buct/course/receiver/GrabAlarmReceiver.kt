package com.buct.course.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.buct.course.academic.AcademicGrabRuntimeStore
import com.buct.course.academic.AcademicGrabScheduler
import com.buct.course.academic.AcademicGatewayFactory
import com.buct.course.manager.SmartSelector
import com.buct.course.manager.TrackedCourse
import com.buct.course.manager.UserManager
import com.buct.course.service.GrabService

class GrabAlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SCHEDULED_GRAB = "com.buct.course.action.SCHEDULED_GRAB"
        const val EXTRA_COURSE_KEYWORDS = "course_keywords"
        const val EXTRA_ACCOUNT_KEY = "account_key"
        const val EXTRA_ACCOUNT_STORAGE_KEY = "account_storage_key"
        const val EXTRA_INTERVAL = "interval"
        const val EXTRA_MAX_RETRY = "max_retry"
        const val EXTRA_PARALLEL_MODE = "parallel_mode"
        const val EXTRA_TRIGGER_AT = "scheduled_trigger_at"
        const val EXTRA_SCHEDULE_ID = "scheduled_id"
        const val EXTRA_TRACKING_ID = "tracking_id"
        private const val TRACKING_NAME = "tracking_name"
        private const val TRACKING_ROUND = "tracking_round"
        private const val TRACKING_CATEGORY = "tracking_category"

        fun putTracking(intent: Intent, course: TrackedCourse) {
            intent.putExtra(EXTRA_TRACKING_ID, course.id)
                .putExtra(TRACKING_NAME, course.name)
                .putExtra(TRACKING_ROUND, course.round)
                .putExtra(TRACKING_CATEGORY, course.category)
        }

        fun tracking(intent: Intent): TrackedCourse? {
            val id = intent.getStringExtra(EXTRA_TRACKING_ID)?.takeIf { it.isNotBlank() } ?: return null
            val name = intent.getStringExtra(TRACKING_NAME)?.takeIf { it.isNotBlank() } ?: return null
            return TrackedCourse(id, name, intent.getStringExtra(TRACKING_ROUND), intent.getStringExtra(TRACKING_CATEGORY))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SCHEDULED_GRAB) return
        val accountStorageKey = intent.getStringExtra(EXTRA_ACCOUNT_STORAGE_KEY).orEmpty()
        val accountKey = intent.getStringExtra(EXTRA_ACCOUNT_KEY).orEmpty()
        if (accountKey.isBlank() || accountStorageKey.isBlank()) return
        if (!AcademicGrabScheduler(context).consume(accountStorageKey, intent)) return

        val user = UserManager.getInstance()
        user.init(context.applicationContext)
        fun fail(reason: String) = appendLog(context, accountStorageKey, "定时任务未启动，$reason")
        if (user.currentAccountKey != accountKey && !user.switchToAccount(accountKey)) {
            return fail("请重新登录创建任务的账号")
        }
        val school = user.currentSchool
        if (user.currentAccountStorageKey != accountStorageKey || school == null || user.isDemoMode) {
            return fail("账号状态已改变")
        }
        if (AcademicGrabRuntimeStore.get(accountStorageKey).running) return fail("已有任务在运行")

        val target = tracking(intent)
        if (intent.hasExtra(EXTRA_TRACKING_ID)) {
            if (target == null || AcademicGatewayFactory.supports(school)) return fail("跟踪目标无效")
            SmartSelector.getInstance().init(context.applicationContext)
            if (TrackedCourse.current() != target) return fail("跟踪课程或轮次已改变，请重新设置")
        }
        val service = Intent(context, GrabService::class.java).apply {
            action = if (target != null) GrabService.ACTION_START_FUZZY_MATCH else GrabService.ACTION_START_QUEUE
            if (target != null) putTracking(this, target)
            putExtra(GrabService.EXTRA_ACCOUNT_KEY, accountKey)
            putExtra(GrabService.EXTRA_ACCOUNT_STORAGE_KEY, accountStorageKey)
            putExtra(GrabService.EXTRA_COURSE_KEYWORDS, intent.getStringExtra(EXTRA_COURSE_KEYWORDS).orEmpty())
            putExtra(GrabService.EXTRA_INTERVAL, intent.getIntExtra(EXTRA_INTERVAL, 1500))
            putExtra(GrabService.EXTRA_MAX_RETRY, intent.getIntExtra(EXTRA_MAX_RETRY, 100))
            putExtra(GrabService.EXTRA_PARALLEL_MODE, target == null && intent.getBooleanExtra(EXTRA_PARALLEL_MODE, false))
        }
        try {
            ContextCompat.startForegroundService(context, service)
            appendLog(context, accountStorageKey, if (target != null) "定时监控已触发" else "定时队列已触发")
        } catch (_: RuntimeException) {
            fail("系统未允许后台启动，请检查应用权限")
        }
    }

    private fun scopedKey(key: String, accountStorageKey: String): String {
        return if (accountStorageKey.isBlank()) key else "${key}_${accountStorageKey}"
    }
    
    private fun appendLog(context: Context, accountStorageKey: String, message: String) {
        val prefs = context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE)
        val logKey = scopedKey("log_text", accountStorageKey)
        val currentLog = prefs.getString(logKey, "").orEmpty()
        val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val newLog = "$currentLog[$timestamp] $message\n"
        prefs.edit().putString(logKey, newLog).apply()
    }
}
