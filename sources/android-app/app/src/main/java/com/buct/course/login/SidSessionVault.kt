package com.buct.course.login

import android.content.Context
import com.buct.course.data.account.AccountScope
import com.buct.course.data.security.AesGcmCipher
import com.buct.course.data.session.EncryptedBlobStore
import com.buct.course.data.store.AtomicFileStore
import com.buct.course.manager.UserManager

/**
 * 统一身份认证会话（sidportal Cookie + WebVPN ticket）的账号级加密存储。
 *
 * 只存本机：AAD 绑定 AccountScope.id，换账号不串会话；解密失败返回空，不删除文件。
 */
class SidSessionVault private constructor(
    private val store: EncryptedBlobStore
) {
    fun readCookies(): String =
        store.readNow(KEY_COOKIES)?.toString(Charsets.UTF_8).orEmpty()

    fun saveCookies(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return
        store.writeNow(KEY_COOKIES, trimmed.toByteArray(Charsets.UTF_8))
    }

    fun readVpnTicket(): String =
        store.readNow(KEY_VPN_TICKET)?.toString(Charsets.UTF_8).orEmpty()

    fun saveVpnTicket(ticket: String) {
        val trimmed = ticket.trim()
        if (trimmed.isBlank()) return
        store.writeNow(KEY_VPN_TICKET, trimmed.toByteArray(Charsets.UTF_8))
    }

    fun clear() {
        store.deleteNow(KEY_COOKIES)
        store.deleteNow(KEY_VPN_TICKET)
    }

    companion object {
        private const val KEY_COOKIES = "sid_portal_cookies"
        private const val KEY_VPN_TICKET = "webvpn_ticket"

        fun forScope(context: Context, scope: AccountScope): SidSessionVault {
            val aad = scope.id.toByteArray(Charsets.UTF_8)
            return SidSessionVault(
                EncryptedBlobStore(
                    files = AtomicFileStore(scope.domainDir(context, "session")),
                    cipher = AesGcmCipher(),
                    aad = aad
                )
            )
        }

        fun current(context: Context): SidSessionVault? {
            val manager = UserManager.getInstance().apply { init(context.applicationContext) }
            val scope = AccountScope.current(manager) ?: return null
            return forScope(context.applicationContext, scope)
        }
    }
}
