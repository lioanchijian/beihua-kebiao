package com.buct.course.toolbox

import android.content.Context
import com.buct.course.login.SidSessionVault
import kotlinx.coroutines.Dispatchers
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
): T = withContext(Dispatchers.IO) {
    val vault = SidSessionVault.current(context)
    toolboxAuthMutex.withLock {
        val cached = vault?.readCookies().orEmpty()
        if (cached.isNotBlank()) importCookies(cached)
        val reused = cached.isNotBlank() && runCatching { authenticateWithSso() }.getOrDefault(false)
        if (!reused) {
            if (username.isBlank() || password.isNullOrEmpty()) {
                throw IOException("当前账号没有保存密码，请先在设置里重新登录")
            }
            val result = loginWithSidCredentials(username, password.toCharArray())
            if (result.isFailure) {
                throw result.exceptionOrNull() ?: IOException("统一身份认证失败")
            }
            val fresh = exportCookies()
            if (fresh.isNotBlank()) vault?.saveCookies(fresh)
        }
    }
    fetch()
}
