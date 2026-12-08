package com.buct.course.data.network

import android.content.Context
import com.buct.course.data.account.AccountScope
import com.buct.course.data.security.AesGcmCipher
import com.buct.course.data.session.EncryptedBlobStore
import com.buct.course.data.store.AtomicFileStore
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject

/**
 * 账号级 CookieJar。
 *
 * 与旧 CourseApiClient.CookieJarImpl 的区别：
 * - 按 domain/path/name 存，不按 host 粗暴覆盖；
 * - expiresAt 过期即不发送，secure Cookie 不发给 http；
 * - 落盘前用 Android Keystore AES-GCM 加密，AAD 绑定账号；
 * - 每个账号独立实例，不存在跨账号串 Cookie。
 */
class AccountCookieJar(
    context: Context,
    private val scope: AccountScope,
    cipher: AesGcmCipher = AesGcmCipher()
) : CookieJar {

    private val store = EncryptedBlobStore(
        files = AtomicFileStore(scope.domainDir(context, "session")),
        cipher = cipher,
        aad = scope.id.toByteArray(Charsets.UTF_8)
    )

    private val cookies = LinkedHashMap<String, Cookie>()

    init {
        load()
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val now = System.currentTimeMillis()
        var changed = false
        for (cookie in cookies) {
            if (cookie.expiresAt <= now) continue
            val key = keyOf(cookie)
            if (this.cookies.put(key, cookie) != cookie) changed = true
        }
        if (changed) persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val expired = ArrayList<String>()
        val result = ArrayList<Cookie>()
        for ((key, cookie) in cookies) {
            if (cookie.expiresAt <= now) {
                expired += key
                continue
            }
            if (cookie.secure && !url.isHttps) continue
            if (cookie.matches(url)) result += cookie
        }
        if (expired.isNotEmpty()) {
            expired.forEach(cookies::remove)
            persist()
        }
        return result
    }

    @Synchronized
    fun snapshot(): List<Cookie> = cookies.values.toList()

    @Synchronized
    fun clear() {
        cookies.clear()
        store.deleteNow(FILE_NAME)
    }

    private fun load() {
        val raw = store.readNow(FILE_NAME) ?: return
        val array = try {
            JSONArray(raw.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            return
        }
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val cookie = fromJson(obj) ?: continue
            if (cookie.expiresAt > System.currentTimeMillis()) {
                cookies[keyOf(cookie)] = cookie
            }
        }
    }

    private fun persist() {
        val array = JSONArray()
        for (cookie in cookies.values) {
            array.put(toJson(cookie))
        }
        store.writeNow(FILE_NAME, array.toString().toByteArray(Charsets.UTF_8))
    }

    private fun toJson(cookie: Cookie): JSONObject = JSONObject().apply {
        put("name", cookie.name)
        put("value", cookie.value)
        put("domain", cookie.domain)
        put("path", cookie.path)
        put("expiresAt", cookie.expiresAt)
        put("secure", cookie.secure)
        put("httpOnly", cookie.httpOnly)
        put("hostOnly", cookie.hostOnly)
    }

    private fun fromJson(obj: JSONObject): Cookie? = try {
        val builder = Cookie.Builder()
            .name(obj.getString("name"))
            .value(obj.getString("value"))
            .path(obj.optString("path", "/"))
            .expiresAt(obj.optLong("expiresAt", Long.MAX_VALUE))
        if (obj.optBoolean("secure", false)) builder.secure()
        if (obj.optBoolean("httpOnly", false)) builder.httpOnly()
        val domain = obj.getString("domain")
        if (obj.optBoolean("hostOnly", false)) {
            builder.hostOnlyDomain(domain)
        } else {
            builder.domain(domain)
        }
        builder.build()
    } catch (_: Exception) {
        null
    }

    private fun keyOf(cookie: Cookie): String =
        "${cookie.domain}|${cookie.path}|${cookie.name}"

    companion object {
        private const val FILE_NAME = "cookies.v1.bin"
    }
}
