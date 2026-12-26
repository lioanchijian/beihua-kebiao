package com.buct.course

import android.app.Application
import com.buct.course.data.AccountDataRegistry
import com.buct.course.login.BuctWebVpn
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.AppearanceSettingsManager
import com.buct.course.manager.AppThemeCoordinator
import com.buct.course.manager.FontScaleManager
import com.buct.course.manager.UserManager
import com.buct.course.ui.system.GlassRuntimeGuard

class CourseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.buct.course.util.DiagLog.init(this)
        accountData = AccountDataRegistry(this)
        configureWebVpn()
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
            if (!BuildConfig.UI_PREVIEW && BuildConfig.BUILD_TYPE != "verify") com.buct.course.analytics.UsageStatsReporter.reportLaunch(this)
            com.buct.course.schedule.ScheduleReminderScheduler.get(this).start(this)
            com.buct.course.service.GradeAlerts.start(this)
            // 自建考试的提醒：每次冷启动重排一遍，代价很小，能兜住漏掉的闹钟
            runCatching { com.buct.course.schedule.ExamReminderScheduler.reschedule(this) }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AppThemeCoordinator.configurationChanged()
    }

    override fun onTerminate() {
        accountData.close()
        super.onTerminate()
    }

    /**
     * WebVPN 只依赖“当前账号”的会话与凭据；配置一次，之后换账号时由回调重新解析，
     * 不把某个账号的 sidportal Cookie / ticket 缓存到进程级。
     */
    private fun configureWebVpn() {
        val app = applicationContext
        BuctWebVpn.init(app)
        BuctWebVpn.configure(
            readSidCookies = { SidSessionVault.current(app)?.readCookies().orEmpty() },
            saveSidCookies = { raw -> SidSessionVault.current(app)?.saveCookies(raw) },
            readSavedCredentials = {
                val manager = UserManager.getInstance().apply { init(app) }
                val name = manager.username.ifBlank { manager.studentId }
                val password = manager.accountPassword
                if (manager.isDemoMode || name.isBlank() || password.isNullOrEmpty()) {
                    null
                } else {
                    name to password.toCharArray()
                }
            },
            readVpnTicket = { SidSessionVault.current(app)?.readVpnTicket().orEmpty() },
            saveVpnTicket = { ticket -> SidSessionVault.current(app)?.saveVpnTicket(ticket) },
            currentAccount = { UserManager.getInstance().currentAccountStorageKey }
        )
    }

    companion object {
        lateinit var accountData: AccountDataRegistry
            private set
    }
}
