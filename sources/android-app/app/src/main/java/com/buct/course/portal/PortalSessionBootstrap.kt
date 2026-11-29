package com.buct.course.portal

import android.content.Context
import com.buct.course.finance.FinanceClient
import com.buct.course.login.BuctWebVpn
import com.buct.course.meol.MeolClient
import com.buct.one.data.session.SidPortalSessionVault

/**
 * 一次统一认证登录后的各业务系统会话引导。
 *
 * 登录页已经用 TGC 建立过一轮会话；工作台打开时如果内存会话丢失（进程重启、
 * 系统回收），这里用本地持久化的 sidportal Cookie 再换一次，不需要用户重新输密码。
 */
object PortalSessionBootstrap {

    data class BootstrapResult(
        val succeeded: List<String> = emptyList(),
        val failed: Map<String, String> = emptyMap()
    ) {
        val allOk: Boolean get() = failed.isEmpty()
        val summary: String
            get() = buildString {
                append("成功 ").append(succeeded.size)
                if (failed.isNotEmpty()) {
                    append("，失败 ").append(failed.size)
                }
            }
    }

    fun hasSidSession(): Boolean = BuctWebVpn.sidCookies().isNotBlank()

    /**
     * 把 App 登录时拿到的 sidportal TGC 复制到各子系统共用的会话仓库。
     * 以前只有各模块自己同步时才写，冷启动后资讯/邮箱/第二课堂会以为“没登录”，
     * 于是又弹一次统一认证。放到启动时同步一次即可复用。
     */
    fun persistSid(context: Context): Boolean {
        val sid = BuctWebVpn.sidCookies()
        if (sid.isBlank()) return false
        if (!sid.contains("SOURCEID_TGC=", ignoreCase = true)) return false
        if (SidPortalSessionVault.readCookies(context).first == sid) return true
        SidPortalSessionVault.saveSidPortalCookies(context, sid)
        return true
    }

    fun tgc(): Pair<String, String> = PortalSsoManager.parseTgc(BuctWebVpn.sidCookies())

    fun ensureCampusNet(userId: String): Result<Unit> = runCatching {
        if (userId.isBlank()) error("缺少学号")
        if (!CampusNetClient.hasSession() && !CampusNetClient.login(userId)) {
            error("校园网免密登录未通过")
        }
    }

    fun ensureMeol(): Result<Unit> = runCatching {
        if (MeolClient.hasSession()) return@runCatching
        val (tgc, rest) = tgc()
        if (tgc.isBlank()) error("统一认证会话已失效，请重新登录")
        MeolClient.login(tgc, rest)
    }

    @Synchronized
    fun ensureFinance(userId: String, force: Boolean = false): Result<Unit> = runCatching {
        if (!force && FinanceClient.hasSession()) return@runCatching
        val (tgc, rest) = tgc()
        if (tgc.isBlank()) error("统一认证会话已失效，请重新登录")
        FinanceClient.login(tgc, rest, userId)
    }

    /**
     * 工作台进入时调用，尽量把已有通道全部点亮。
     * 单个系统失败不阻断其它系统。
     */
    fun ensureAll(userId: String): BootstrapResult {
        val ok = mutableListOf<String>()
        val fail = linkedMapOf<String, String>()

        ensureCampusNet(userId)
            .onSuccess { ok += "校园网" }
            .onFailure { fail["校园网"] = it.message ?: "失败" }

        ensureMeol()
            .onSuccess { ok += "北化在线" }
            .onFailure { fail["北化在线"] = it.message ?: "失败" }

        ensureFinance(userId)
            .onSuccess { ok += "财务" }
            .onFailure { fail["财务"] = it.message ?: "失败" }

        // 校内综合资讯 / 第二课堂 / 校园卡 / 教务等校外只能走 WebVPN 的域名，
        // 票据过期时表现是「打开空白或回到登录页」，所以跟着 TGC 一起提前换票。
        if (hasSidSession()) {
            runCatching {
                val ticket = BuctWebVpn.ensureTicket(forceRefresh = false)
                if (ticket.isNullOrBlank()) {
                    error(BuctWebVpn.lastFailure().ifBlank { "换票失败" })
                }
            }
                .onSuccess { ok += "WebVPN" }
                .onFailure { fail["WebVPN"] = it.message ?: "失败" }
        }

        return BootstrapResult(ok, fail)
    }
}