package com.buct.course.portal

import android.content.Context
import com.buct.course.manager.UserManager
import com.buct.one.data.sync.SsoSilentRelogin
import com.buct.one.data.sync.TheolSyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 前台会话保活器。
 *
 * 统一认证 TGC 是北化在线 / 财务 / 实践教学 / 第二课堂 / 体测 / 邮箱 / 资讯等所有子系统的根凭证：
 * - 每 [INTERVAL_MS] 检查一次，失效就用本机加密保存的学号密码静默重登并写回 Cookie；
 * - TGC 有效时让各业务系统按需补建自己的会话（已有的直接跳过，不重复登录）；
 * - 任一子系统失败不会阻断其它子系统。
 *
 * 不持有 Activity，进程退到后台后停止，下次回前台立即续一次。
 */
object SessionKeeper {

    private const val INTERVAL_MS = 8 * 60 * 1000L

    private var job: Job? = null
    private var networkJob: Job? = null
    private val renewMutex = Mutex()

    fun start(context: Context, scope: CoroutineScope) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        com.buct.course.util.DiagLog.i("SessionKeeper", "启动 8 分钟续期循环")
        job = scope.launch(Dispatchers.IO) {
            renewNow(app)
            while (isActive) {
                delay(INTERVAL_MS)
                renewNow(app)
            }
        }
        networkJob = scope.launch(Dispatchers.IO) {
            NetworkMonitor.changes.collect {
                com.buct.course.util.DiagLog.i("SessionKeeper", "网络切换，立即续期一次")
                renewNow(app)
            }
        }
    }

    fun stop() {
        job?.cancel()
        networkJob?.cancel()
        job = null
        networkJob = null
    }

    /** 立即续期一次；返回各业务系统的结果，失败只记录不抛出。 */
    suspend fun renewNow(context: Context): PortalSessionBootstrap.BootstrapResult = withContext(Dispatchers.IO) {
        renewMutex.withLock { renewNowInternal(context.applicationContext) }
    }

    private suspend fun renewNowInternal(app: Context): PortalSessionBootstrap.BootstrapResult {
        val user = UserManager.getInstance().apply { init(app) }
        val userId = user.studentId.orEmpty().ifBlank { user.username.orEmpty() }

        // 研究生（南软 GMIS）是独立账号体系，登录必须学号+密码+图形验证码，
        // 不能拿本科统一认证去静默续期；保持原有「单独弹窗登录」的行为，其余系统全部跟随账号登录。
        if (user.currentSchool?.id == "buct_yjs") {
            com.buct.course.util.DiagLog.i("SessionKeeper", "研究生账号：跳过静默续期，等待单独登录弹窗")
            return PortalSessionBootstrap.BootstrapResult(
                failed = mapOf("研究生" to "需要单独登录")
            )
        }

        // 1) 根凭证：TGC 没有或已过期时先静默重登，成功后会写回统一的 SessionVault。
        if (!PortalSessionBootstrap.hasSidSession() && SsoSilentRelogin.hasSavedCredentials(app)) {
            val ok = runCatching { TheolSyncService.getInstance(app).renewSsoSession(force = true) }
                .getOrDefault(false)
            com.buct.course.util.DiagLog.i("SessionKeeper", "TGC 静默重登 ok=$ok")
        }

        // 2) WebVPN 票据：校内资讯 / 第二课堂 / 校园卡等校外入口都靠它，提前换票而不是等页面打不开。
        val vpnTicket = runCatching {
            com.buct.course.login.BuctWebVpn.init(app)
            com.buct.course.login.BuctWebVpn.ensureTicket(forceRefresh = true)
        }.getOrNull()
        com.buct.course.util.DiagLog.i(
            "SessionKeeper",
            "WebVPN 换票=${!vpnTicket.isNullOrBlank()} reason=${com.buct.course.login.BuctWebVpn.lastFailure()}"
        )

        // 3) 各业务系统会话。拿不到学号时也不影响 TGC/WebVPN 续期。
        var result = if (userId.isBlank()) {
            PortalSessionBootstrap.BootstrapResult()
        } else {
            runCatching { PortalSessionBootstrap.ensureAll(userId) }
                .getOrElse {
                    PortalSessionBootstrap.BootstrapResult(failed = mapOf("统一认证" to (it.message ?: "续期失败")))
                }
        }

        // 4) 业务会话仍失败时，强制换一次 TGC 再重试。财务 / 北化在线对 TGC 时效最敏感。
        if (result.failed.isNotEmpty() && SsoSilentRelogin.hasSavedCredentials(app)) {
            val renewed = runCatching { TheolSyncService.getInstance(app).renewSsoSession(force = true) }
                .getOrDefault(false)
            if (renewed) {
                result = runCatching { PortalSessionBootstrap.ensureAll(userId) }
                    .getOrElse { result }
            }
        }

        // 5) 校园卡：没会话时抓教务/财务里的身份证后六位自动登录一次，成功后续期由 CardSyncService 自理。
        if (userId.isNotBlank()) {
            runCatching {
                val card = com.buct.one.data.sync.CardSyncService.getInstance(app)
                if (!card.canAutoSync()) card.tryAutoLogin()
            }.onFailure { com.buct.course.util.DiagLog.w("SessionKeeper", "校园卡自动登录失败: ${it.message}") }
        }

        com.buct.course.util.DiagLog.i("SessionKeeper", "续期完成 ${result.summary}")
        return result
    }
}
