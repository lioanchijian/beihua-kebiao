package com.buct.course.toolbox

import android.content.Context
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.SyncSettings
import com.buct.course.manager.UserManager
import com.buct.course.network.CourseApiClient
import com.buct.course.toolbox.jwnotice.JwNoticeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 工具箱平台域统一认证：优先复用 sidportal 会话，失败才用当前账号的教务密码做一次 SSO。
 *
 * 所有调用都在 IO 线程；Cookie 只写入账号级加密存储，不落明文。
 *
 * 认证阶段串行：工具箱首页同时刷新多个模块时，如果每个模块各自用密码登录，
 * 新 TGT 会轮流让上一个会话失效，导致财务/邮箱等随机失败。
 * 这里只锁“读缓存 → 验证/登录 → 写回 Cookie”这一段，真正的业务请求仍在锁外并发。
 */
private val toolboxAuthMutex = Mutex()

suspend fun <T> withToolboxSso(
    context: Context,
    username: String,
    password: String?,
    importCookies: (String) -> Unit,
    authenticateWithSso: () -> Boolean,
    loginWithSidCredentials: (String, CharArray) -> Result<Unit>,
    exportCookies: () -> String,
    fetch: () -> T
): T {
    val user = UserManager.getInstance()
    val expected = user.sessionState.token
    return withContext(Dispatchers.IO) {
        fun checkSession() {
            ensureActive()
            if (!SyncSettings.enabled(context)) throw IOException("在线同步已关闭")
            if (!user.sessionState.isCurrent(expected) || username !in listOf(user.studentId, user.username))
                throw IOException("登录状态已变更，请重新查询")
        }
        checkSession()
        val vault = SidSessionVault.current(context)
        toolboxAuthMutex.withLock {
            checkSession()
            val cached = vault?.readCookies().orEmpty().takeIf(::hasPortalSession).orEmpty()
            if (cached.isNotBlank()) importCookies(cached)
            // 只有确认会话不再可用时才进入密码登录。网络故障、取消和证书错误原样向上传递。
            val reused = cached.isNotBlank() && authenticateWithSso()
            checkSession()
            if (!reused) {
                if (username.isBlank() || password.isNullOrEmpty()) {
                    throw IOException("当前账号没有保存密码，请先在设置里重新登录")
                }
                val chars = password.toCharArray()
                try { loginWithSidCredentials(username, chars).getOrThrow() } finally { chars.fill('\u0000') }
                checkSession()
            }
            val fresh = exportCookies()
            if (hasPortalSession(fresh) && fresh != cached && vault?.readCookies().orEmpty().let { it == cached || !hasPortalSession(it) })
                vault?.saveCookies(fresh)
        }
        checkSession()
        fetch().also { checkSession() }
    }
}

internal fun hasPortalSession(header: String): Boolean = header.split(';').any {
    val part = it.trim()
    part.startsWith("SOURCEID_TGC=", true) && part.substringAfter('=').isNotBlank()
}

/** 本科消息与课表共用已登录的正方会话。研究生 GMIS Cookie 不能发到正方。 */
internal suspend fun <T> withJwSession(context: Context, user: UserManager, client: JwNoticeClient, fetch: () -> T): T {
    val token = user.sessionState.token
    if (user.currentSchool?.id != "buct" || !user.hasSavedCookie()) {
        return withToolboxSso(context, user.studentId.ifBlank { user.username }, user.accountPassword,
            client::importSidPortalCookies, client::authenticateWithSso, client::loginWithSidCredentials,
            client::exportSidPortalCookieHeader, fetch)
    }
    val cookie = user.savedCookie
    return withContext(Dispatchers.IO) {
        if (!SyncSettings.enabled(context)) throw IOException("在线同步已关闭")
        if (!user.sessionState.isCurrent(token)) throw IOException("登录状态已变更")
        client.importJwCookies(cookie)
        try {
            fetch().also { if (!user.sessionState.isCurrent(token)) throw IOException("登录状态已变更") }
        } catch (e: JwNoticeClient.JwAuthExpiredException) {
            CourseApiClient.getInstance().notifyCookieExpired(token)
            throw e
        }
    }
}
