package com.buct.course.toolbox.ecard

import android.content.Context
import com.buct.course.manager.CredentialStore
import org.json.JSONObject

/**
 * 校园卡的本地加密存储：记住的查询密码 + 上次会话（webportal cookie / RSA 公钥）。
 *
 * 参照旧版 CardSessionVault：凭据只存本机、Keystore 加密。
 * 这里不另造一套加密，直接复用 App 已有的 [CredentialStore]（键名做了区分，不会和教务密码混在一起）。
 */
object EcardStore {

    private fun passwordKey(accountKey: String) = "$accountKey#ecard.pwd"
    private fun idCardKey(accountKey: String) = "$accountKey#ecard.idcard"
    private fun sessionKey(accountKey: String) = "$accountKey#ecard.session"

    data class StoredSession(val cookie: String, val publicKey: String, val idserial: String) {
        val valid: Boolean get() = cookie.isNotBlank() && idserial.isNotBlank()
    }

fun rememberedPassword(context: Context, accountKey: String): String? =
        CredentialStore.load(context, passwordKey(accountKey))?.takeIf { it.isNotEmpty() }

    /** [password] 为 null 表示不记住（清掉已存的）。 */
    fun savePassword(context: Context, accountKey: String, password: String?) {
        if (password.isNullOrEmpty()) CredentialStore.remove(context, passwordKey(accountKey))
        else CredentialStore.save(context, passwordKey(accountKey), password)
    }

    /**
     * 身份证号只存本机（Keystore 加密），不上传任何服务器。
     * 校园卡的默认查询密码就是后六位，存下来后冷启动不必再依赖教务/财务会话。
     */
    fun saveIdCard(context: Context, accountKey: String, idCard: String?) {
        val trimmed = idCard.orEmpty().trim().uppercase()
        if (trimmed.length < 6) CredentialStore.remove(context, idCardKey(accountKey))
        else CredentialStore.save(context, idCardKey(accountKey), trimmed)
    }

    fun rememberedIdCard(context: Context, accountKey: String): String? =
        CredentialStore.load(context, idCardKey(accountKey))?.takeIf { it.length >= 6 }

    /** 校园卡默认密码：身份证后六位。 */
    fun defaultPasswordFromIdCard(idCard: String?): String? =
        idCard?.trim()?.takeLast(6)?.takeIf { it.length == 6 }

    fun readSession(context: Context, accountKey: String): StoredSession? = runCatching {
        CredentialStore.load(context, sessionKey(accountKey))?.let { raw ->
            val obj = JSONObject(raw)
            StoredSession(
                cookie = obj.optString("cookie"),
                publicKey = obj.optString("pubkey"),
                idserial = obj.optString("idserial")
            ).takeIf { it.valid }
        }
    }.getOrNull()

    /** 登录成功 / 会话轮换后调用。 */
    fun saveSession(context: Context, accountKey: String, idserial: String) {
        val (cookie, publicKey) = EcardClient.exportSession()
        if (cookie.isBlank() || idserial.isBlank()) return
        CredentialStore.save(
            context, sessionKey(accountKey),
            JSONObject().put("cookie", cookie).put("pubkey", publicKey).put("idserial", idserial).toString()
        )
    }

    fun clearSession(context: Context, accountKey: String) {
        CredentialStore.remove(context, sessionKey(accountKey))
    }
}

