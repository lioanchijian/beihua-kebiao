package com.buct.course.toolbox.campusnet

import android.content.Context
import com.buct.course.CourseApplication
import com.buct.course.data.network.CampusHttpClient
import com.buct.course.manager.UserManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 校园网只读仓库。
 *
 * 每个账号独立：数据写入 AccountScope 下的 campus_net_status.json；
 * 不读取 campus/default，也不碰旧平台的 CampusNetStore。
 */
class CampusNetRepository(context: Context) {

    private val appContext = context.applicationContext
    private val http by lazy { CampusHttpClient(CookieJar.NO_COOKIES) }

    fun cached(): CampusNetStatus? {
        val container = container() ?: return null
        return runCatching {
            container.json.readNow(FILE_NAME)?.let(CampusNetStatus::fromJson)
        }.getOrNull()
    }

    suspend fun refresh(): Result<CampusNetStatus> = withContext(Dispatchers.IO) {
        val container = container()
            ?: return@withContext Result.failure(IOException("请先登录教务账号，再查询校园网"))
        val now = System.currentTimeMillis()
        val callback = "buct_${now}"
        val url = "https://tree.buct.edu.cn/cgi-bin/rad_user_info".toHttpUrl().newBuilder()
            .addQueryParameter("callback", callback)
            .addQueryParameter("_", now.toString())
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", CampusHttpClient.DEFAULT_USER_AGENT)
            .header("Referer", "https://tree.buct.edu.cn/")
            .build()
        try {
            http.newCall(request).execute().use { response ->
                if (response.code in 300..399) {
                    throw IOException("校园网网关要求先连接校园网或完成认证")
                }
                if (!response.isSuccessful) {
                    throw IOException("校园网网关返回 HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val status = CampusNetParser.parse(body).copy(capturedAtMillis = now)
                container.json.writeNow(FILE_NAME, status.toJson())
                Result.success(status)
            }
        } catch (e: Throwable) {
            Result.failure(IOException(readableMessage(e), e))
        }
    }

    private fun container() = runCatching {
        val user = UserManager.getInstance().apply { init(appContext) }
        CourseApplication.accountData.current(user)
    }.getOrNull()

    private fun readableMessage(error: Throwable): String = when (error) {
        is UnknownHostException, is ConnectException, is SocketTimeoutException ->
            "无法连接校园网网关，请确认已连接校园网"
        is IOException -> error.message?.takeIf { it.isNotBlank() } ?: "校园网查询失败"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "校园网查询失败"
    }

    companion object {
        private const val FILE_NAME = "campus_net_status.json"
    }
}
