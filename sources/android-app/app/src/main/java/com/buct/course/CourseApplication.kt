package com.buct.course

import android.app.Application
import com.buct.course.manager.AppearanceSettingsManager
import com.buct.course.manager.AppThemeCoordinator
import com.buct.course.manager.FontScaleManager
import com.buct.course.ui.system.GlassRuntimeGuard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class CourseApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()
        GlassRuntimeGuard.initialize(this)
        AppearanceSettingsManager.initialize(this)
        FontScaleManager.initialize(this)
        com.buct.course.manager.BottomNavPreferences.initialize(this)
        AppThemeCoordinator.initialize(this)
        val processName = if (android.os.Build.VERSION.SDK_INT >= 28) getProcessName() else {
            getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
                ?.firstOrNull { it.pid == android.os.Process.myPid() }?.processName
        }
        if (processName == packageName) {
            com.buct.course.util.DiagLog.init(this)
            val appContext = this
            com.buct.course.login.BuctWebVpn.configure(
                readSidCookies = {
                    com.buct.one.data.session.SidPortalSessionVault.readCookies(appContext).first
                },
                saveSidCookies = {
                    com.buct.one.data.session.SidPortalSessionVault.saveSidPortalCookies(appContext, it)
                },
                readSavedCredentials = {
                    val manager = com.buct.course.manager.UserManager.getInstance().apply { init(appContext) }
                    val name = manager.username.ifBlank { manager.studentId.orEmpty() }
                    val password = manager.accountPassword
                    if (manager.isDemoMode || name.isBlank() || password.isNullOrEmpty()) null
                    else name to password.toCharArray()
                },
                readVpnTicket = {
                    com.buct.one.data.session.SidPortalSessionVault.readVpnTicket(appContext)
                },
                saveVpnTicket = {
                    com.buct.one.data.session.SidPortalSessionVault.saveVpnTicket(appContext, it)
                }
            )
            runCatching { com.buct.course.portal.PortalSessionBootstrap.persistSid(this) }
            com.buct.course.analytics.UsageStatsReporter.reportLaunch(this)
            // 进程内常驻续期：统一认证 TGC + WebVPN 票据 + 财务/北化在线等业务会话，
            // 校内综合资讯、第二课堂、校园卡这些依赖 WebVPN 的入口不用再手动重登。
            com.buct.course.portal.SessionKeeper.start(this, appScope)
            com.buct.course.portal.NetworkMonitor.start(this)
            com.buct.course.schedule.ScheduleReminderScheduler.get(this).start(this)
            // 自建考试的提醒：每次冷启动重排一遍，代价很小，能兜住漏掉的闹钟
            runCatching { com.buct.course.schedule.ExamReminderScheduler.reschedule(this) }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppThemeCoordinator.configurationChanged()
    }
}
