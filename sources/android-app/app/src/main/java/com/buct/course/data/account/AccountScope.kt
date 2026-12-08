package com.buct.course.data.account

import android.content.Context
import com.buct.course.manager.UserManager
import java.io.File
import java.security.MessageDigest

/**
 * 一次登录对应的不可变数据作用域。
 *
 * 新数据层里，Store、CookieJar、SessionVault、Repository 都必须绑定到某一个
 * [AccountScope]；禁止再出现 `campus/default` 这种跨账号共享目录。
 */
data class AccountScope(
    val schoolId: String,
    val accountKey: String,
    val studentId: String,
    val displayName: String
) {
    val id: String = stableId(accountKey)

    fun rootDir(context: Context): File =
        File(File(context.applicationContext.filesDir, "accounts"), id).apply { mkdirs() }

    fun domainDir(context: Context, domain: String): File {
        require(domain.isNotBlank()) { "domain must not be blank" }
        require(!domain.contains('/') && !domain.contains('\\')) { "domain must be a single path segment" }
        return File(rootDir(context), domain).apply { mkdirs() }
    }

    fun cacheDir(context: Context, domain: String): File {
        require(domain.isNotBlank()) { "domain must not be blank" }
        return File(File(context.applicationContext.cacheDir, "accounts/$id"), domain).apply { mkdirs() }
    }

    companion object {
        private val SAFE_KEY = Regex("[^A-Za-z0-9._-]")

        fun current(userManager: UserManager): AccountScope? {
            val school = userManager.currentSchool ?: return null
            val accountKey = userManager.currentAccountKey
                .takeIf { it.isNotBlank() }
                ?: buildString {
                    append(school.id)
                    append("::")
                    append(userManager.studentId.ifBlank { userManager.username })
                }
            if (accountKey.isBlank() || accountKey == "::") return null
            return AccountScope(
                schoolId = school.id,
                accountKey = accountKey,
                studentId = userManager.studentId,
                displayName = userManager.studentName
            )
        }

        fun stableId(accountKey: String): String {
            val normalized = accountKey.trim().ifBlank { "anonymous" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(normalized.toByteArray(Charsets.UTF_8))
            return digest.take(16).joinToString("") { "%02x".format(it) }
        }

        fun safeFileName(raw: String): String =
            raw.trim().replace(SAFE_KEY, "_").take(80).ifBlank { "unnamed" }
    }
}
