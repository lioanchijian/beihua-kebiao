package com.buct.course.toolbox.campusnet

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.buct.course.CourseApplication
import com.buct.course.data.network.CampusHttpClient
import com.buct.course.manager.SyncSettings
import com.buct.course.manager.UserManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** rad_user_info 查询的是请求出口。这里不能使用会自动转发到 WebVPN 的校园客户端。 */
class CampusNetRepository(context: Context) {
    private val app = context.applicationContext
    private val user = UserManager.getInstance().apply { init(app) }
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    private fun wifi(): Network? {
        val active = connectivity?.activeNetwork ?: return null
        val caps = connectivity.getNetworkCapabilities(active) ?: return null
        return active.takeIf {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }

    private fun mine(status: CampusNetStatus) = (status.online || status.selfService) &&
        CampusNetParser.belongsTo(status.username, user.studentId.orEmpty(), user.username.orEmpty())

    fun cached(): CampusNetStatus? = runCatching {
        val expected = user.sessionState.token
        val store = CourseApplication.accountData.current(user)?.json ?: return null
        val json = store.readNow(FILE_NAME) ?: return null
        // 旧版本按出口 IP 缓存过未经核对的结果，不能展示或用于速览。
        if (!json.optBoolean("verifiedDirect", false) && !json.optBoolean("verifiedService", false)) {
            store.deleteNow(FILE_NAME)
            return null
        }
        CampusNetStatus.fromJson(json).takeIf { user.sessionState.isCurrent(expected) && mine(it) }
    }.getOrNull()

    suspend fun refresh(preferService: Boolean = false): Result<CampusNetStatus> = withContext(Dispatchers.IO) {
        val expected = user.sessionState.token
        try {
            fun checkOwner() {
                ensureActive()
                if (!SyncSettings.enabled(app)) throw QueryError("在线同步已关闭，仅显示上次核验记录")
                if (!user.isLoggedIn || !user.sessionState.isCurrent(expected))
                    throw QueryError("登录状态已变化，请重新查询")
            }
            checkOwner()
            val store = CourseApplication.accountData.current(user)?.json ?: throw QueryError("请先登录教务账号")
            val network = wifi()
            val direct = if (preferService || network == null) null else try {
                readDirect(network).takeIf { wifi() == network && mine(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            checkOwner()
            val status = direct ?: CampusSelfService.fetch(user.studentId.orEmpty(), user.username.orEmpty())
            checkOwner()
            if (!mine(status)) throw CampusSelfService.Unverified()
            if (!status.selfService && network != wifi()) throw QueryError("网络已切换，请重新查询")
            val mark = if (status.selfService) "verifiedService" else "verifiedDirect"
            store.writeNow(FILE_NAME, status.toJson().put(mark, true))
            Result.success(status)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // 网关错误正文、JSON 解析异常可能包含其他用户的字段。
            Result.failure(when (error) {
                is QueryError, is CampusSelfService.LoginRequired, is CampusSelfService.Unverified -> error
                else -> IOException("暂时无法查询校园网，请检查网络或稍后重试", error)
            })
        }
    }

    private fun readDirect(network: Network): CampusNetStatus {
        val now = System.currentTimeMillis()
        val url = "https://tree.buct.edu.cn/cgi-bin/rad_user_info".toHttpUrl().newBuilder()
            .addQueryParameter("callback", "buct_$now")
            .addQueryParameter("_", now.toString()).build()
        val request = Request.Builder().url(url)
            .header("User-Agent", CampusHttpClient.DEFAULT_USER_AGENT)
            .header("Referer", "https://tree.buct.edu.cn/")
            .header("Cache-Control", "no-store").build()
        // DNS 与套接字绑定同一个 Wi-Fi，不借用移动数据、网关代查或另一张网的连接池。
        val client = OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String) = network.getAllByName(hostname)
                    .sortedByDescending { it is Inet4Address }
            })
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS)
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw QueryError("校园网网关暂不可用，请确认已认证 BUCT")
            CampusNetParser.parse(response.body?.string().orEmpty()).copy(capturedAtMillis = now)
        }
    }

    private class QueryError(message: String) : IOException(message)

    companion object {
        private const val FILE_NAME = "campus_net_status.json"
    }
}
