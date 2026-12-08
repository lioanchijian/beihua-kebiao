package com.buct.course.data.network

import java.io.Closeable
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 账号级校园 HTTP 客户端。
 *
 * 明确不安装 trust-all X509TrustManager，也不关闭 hostnameVerifier；
 * TLS 校验失败就让请求失败，由页面提示用户，不静默降级。
 * 登录跳转由调用方显式处理，所以默认关闭自动重定向，避免把 302 里的票据带到错误主机。
 */
class CampusHttpClient(
    cookieJar: CookieJar,
    userAgent: String = DEFAULT_USER_AGENT
) : Closeable {

    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    fun newCall(request: Request): Call = client.newCall(request)

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        client.cache?.close()
    }

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
