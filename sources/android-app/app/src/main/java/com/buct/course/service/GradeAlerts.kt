package com.buct.course.service

import android.app.*
import android.app.job.*
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.buct.course.MainActivity
import com.buct.course.R
import com.buct.course.academic.AcademicStudyBridge
import com.buct.course.academic.AcademicStudyReader
import com.buct.course.manager.SessionToken
import com.buct.course.manager.SyncSettings
import com.buct.course.manager.UserManager
import com.buct.course.network.CourseApiClient
import com.buct.course.network.SessionExpiredException
import com.buct.course.network.academicBody
import com.buct.course.ui.route.GradesLogic
import com.buct.course.ui.screen.GradeItemUi
import com.buct.course.utils.SessionRecoveryResult
import com.buct.course.utils.SessionRenewer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.security.MessageDigest

/** 只记已公布的课程标识。临时缺行、排序变化和分项补齐都不重复提醒。 */
internal fun publishedKeys(grades: List<GradeItemUi>): Set<String> = grades.mapNotNull { grade ->
    val score = grade.grade.trim().lowercase()
    if (score in setOf("", "-", "--", "null", "暂无", "未录入", "未出", "未公布", "待公布", "未评定", "待录入")) return@mapNotNull null
    val key = grade.jxbId.takeUnless { it.isBlank() || it == "null" }
        ?: grade.courseCode.takeUnless { it.isBlank() || it == "null" }
        ?: grade.courseName.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
    MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
}.toSet()

internal fun newlyPublished(previous: Set<String>?, current: Set<String>): Int =
    if (previous == null) 0 else (current - previous).size

object GradeAlerts {
    const val ACTION = "com.buct.course.OPEN_GRADES"
    private const val CHANNEL = "grade_publication"
    private const val JOB = 260912
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(context: Context) = context.getSharedPreferences("grade_alerts", Context.MODE_PRIVATE)
    private val user get() = UserManager.getInstance()
    private fun account() = user.currentAccountStorageKey

    fun enabled(context: Context): Boolean = prefs(context).getBoolean("enabled_${account()}", false)

    fun start(context: Context) {
        scope.launch {
            user.sessionState.state.map { it.token.accountStorageKey }.distinctUntilChanged().collect {
                reconcile(context)
            }
        }
    }

    @Synchronized fun setEnabled(context: Context, value: Boolean) {
        val key = account()
        val editor = prefs(context).edit().putBoolean("enabled_$key", value)
        if (!value) prefs(context).all.keys.filter { it.startsWith("seen:$key:") }.forEach { editor.remove(it) }
        editor.apply()
        reconcile(context.applicationContext)
    }

    @Synchronized fun reconcile(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return
        if (!enabled(context) || !SyncSettings.enabled(context) || user.isDemoMode ||
            user.currentSchool?.id !in setOf("buct", "buct_yjs") || !user.hasSavedCookie()) {
            jobs.cancel(JOB)
            context.getSystemService(NotificationManager::class.java)?.cancel(JOB)
            return
        }
        if (jobs.getPendingJob(JOB) == null) {
            jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, GradeCheckService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(30 * 60_000L)
                .setPersisted(true).build())
        }
        val app = context.applicationContext
        scope.launch { runCatching { checkNow(app, false) } }
    }

    private fun canCheck(context: Context, token: SessionToken) =
        user.sessionState.isCurrent(token) && !user.isDemoMode && enabled(context) &&
            SyncSettings.enabled(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

    suspend fun checkNow(context: Context, allowRenew: Boolean) {
        val token = user.sessionState.token
        if (!canCheck(context, token)) return
        val school = user.currentSchool ?: return
        val semester = AcademicStudyReader.calendarTerm().id
        val grades = when (school.id) {
            "buct" -> {
                val json = try {
                    academicBody { CourseApiClient.getInstance().fetchGrades(school, semester, it) }
                } catch (expired: SessionExpiredException) {
                    if (allowRenew && canCheck(context, token) && user.canAutoRelogin()) {
                        val recovered = suspendCancellableCoroutine<Boolean> { cont ->
                            SessionRenewer.request(token, background = true) {
                                if (cont.isActive) cont.resumeWith(Result.success(it is SessionRecoveryResult.Recovered))
                            }
                        }
                        if (recovered && account() == token.accountStorageKey) checkNow(context, false)
                    }
                    return
                }
                if (!GradesLogic.validGradePayload(json)) return
                GradesLogic.parseGradesJson(json)
            }
            "buct_yjs" -> AcademicStudyBridge.reader(school, token.accountStorageKey, token)
                .grades().grades.map(AcademicStudyBridge::grade)
            else -> return
        }
        record(context, token, semester, grades)
    }

    @Synchronized fun record(context: Context, token: SessionToken, semester: String, grades: List<GradeItemUi>) {
        if (!canCheck(context, token)) return
        // GMIS 返回整份成绩单，本科接口按学期返回。
        val term = if (user.currentSchool?.id == "buct_yjs") "gmis" else semester
        val key = "seen:${token.accountStorageKey}:$term"
        val old = prefs(context).getStringSet(key, null)
        val current = publishedKeys(grades)
        val count = newlyPublished(old, current)
        if (count > 0 && !postNotification(context, count)) return
        if (old == null || count > 0) prefs(context).edit().putStringSet(key, old.orEmpty() + current).apply()
    }

    @Suppress("MissingPermission")
    internal fun postNotification(context: Context, count: Int): Boolean = runCatching {
        if (count <= 0 || !NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "新成绩提醒", NotificationManager.IMPORTANCE_DEFAULT))
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        val intent = Intent(context, MainActivity::class.java).setAction(ACTION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(context, JOB, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(JOB, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_course_reminder)
            .setContentTitle("有新成绩公布")
            .setContentText("发现 $count 门课程的新成绩，点击查看")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true).setContentIntent(pending).build())
        true
    }.getOrDefault(false)
}

class GradeCheckService : JobService() {
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                withContext(Dispatchers.IO) { GradeAlerts.checkNow(applicationContext, true) }
            } catch (_: Exception) {
                // 网络故障、需要验证或账号变化均保留基线，等待下一轮。
            } finally {
                if (isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}
