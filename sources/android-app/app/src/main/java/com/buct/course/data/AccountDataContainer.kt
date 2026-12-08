package com.buct.course.data

import android.content.Context
import com.buct.course.data.account.AccountScope
import com.buct.course.data.network.AccountCookieJar
import com.buct.course.data.network.CampusHttpClient
import com.buct.course.data.store.AtomicFileStore
import com.buct.course.data.store.AtomicJsonStore
import com.buct.course.manager.UserManager
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * 一个账号的全部运行期数据入口。UI/Repository 只能通过它拿 Cookie、HTTP、存储，
 * 不允许再直接访问全局 prefs 或全局静态 Store。
 */
class AccountDataContainer(
    context: Context,
    val scope: AccountScope
) : Closeable {

    private val appContext = context.applicationContext

    val cookieJar: AccountCookieJar by lazy { AccountCookieJar(appContext, scope) }

    private val httpHolder = lazy { CampusHttpClient(cookieJar) }

    val http: CampusHttpClient get() = httpHolder.value

    val json: AtomicJsonStore by lazy {
        AtomicJsonStore(AtomicFileStore(scope.rootDir(appContext)))
    }

    val files: AtomicFileStore by lazy { AtomicFileStore(scope.rootDir(appContext)) }

    override fun close() {
        if (httpHolder.isInitialized()) httpHolder.value.close()
    }
}

/**
 * 账号容器注册表。切换账号只是换 [AccountScope.id]，
 * 不是把 B 的数据写进 A 的 `campus/default`。
 */
class AccountDataRegistry(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val containers = ConcurrentHashMap<String, AccountDataContainer>()

    fun forScope(scope: AccountScope): AccountDataContainer =
        containers.computeIfAbsent(scope.id) { AccountDataContainer(appContext, scope) }

    fun current(userManager: UserManager): AccountDataContainer? {
        val scope = AccountScope.current(userManager) ?: return null
        return forScope(scope)
    }

    fun evict(scope: AccountScope) {
        containers.remove(scope.id)?.close()
    }

    override fun close() {
        containers.values.forEach { it.close() }
        containers.clear()
    }
}
