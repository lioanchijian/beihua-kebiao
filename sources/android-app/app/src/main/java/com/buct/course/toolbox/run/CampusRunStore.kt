package com.buct.course.toolbox.run

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 校园跑账号与本地目标存储。
 *
 * 只保存登录令牌和上传令牌，不保存同学校园跑密码；令牌过期时再让用户输入密码。
 */
class CampusRunStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("campus_run_accounts_v1", Context.MODE_PRIVATE)
    private val targetPrefs = appContext.getSharedPreferences("tygl_run_targets", Context.MODE_PRIVATE)

    fun accounts(): List<CampusRunAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val result = ArrayList<CampusRunAccount>(array.length())
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { result.add(CampusRunAccount.fromJson(it)) }
            }
            result.sortedByDescending { it.lastUsedAt }
        }.getOrDefault(emptyList())
    }

    fun saveAccount(account: CampusRunAccount) {
        val list = accounts().toMutableList()
        val index = list.indexOfFirst { it.studentNo == account.studentNo }
        if (index >= 0) list[index] = account else list.add(account)
        persist(list)
        select(account.studentNo)
    }

    fun removeAccount(studentNo: String) {
        val list = accounts().filterNot { it.studentNo == studentNo }
        persist(list)
        if (selectedStudentNo() == studentNo) {
            prefs.edit().remove(KEY_SELECTED).apply()
        }
    }

    fun selectedStudentNo(): String? = prefs.getString(KEY_SELECTED, null)?.takeIf { it.isNotBlank() }

    fun select(studentNo: String) {
        prefs.edit().putString(KEY_SELECTED, studentNo).apply()
    }

    fun selectedAccount(): CampusRunAccount? {
        val no = selectedStudentNo() ?: return null
        return accounts().firstOrNull { it.studentNo == no }
    }

    private fun persist(list: List<CampusRunAccount>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_ACCOUNTS, array.toString()).apply()
    }

    fun targetFor(studentNo: String, termLabel: String): Int {
        val key = "${studentNo}_${termLabel}"
        return targetPrefs.getInt(key, DEFAULT_TARGET).coerceIn(1, 300)
    }

    fun setTarget(studentNo: String, termLabel: String, target: Int) {
        targetPrefs.edit().putInt("${studentNo}_${termLabel}", target.coerceIn(1, 300)).apply()
    }

    /** 给设置页或调试页导出一份账号摘要，不包含任何令牌。 */
    fun accountSummary(): JSONArray {
        val array = JSONArray()
        accounts().forEach { account ->
            array.put(
                JSONObject().apply {
                    put("studentNo", account.studentNo)
                    put("name", account.studentName)
                    put("hasLoginToken", account.loginToken.isNotBlank())
                    put("loginTokenExpire", account.loginTokenExpire)
                }
            )
        }
        return array
    }

    companion object {
        private const val KEY_ACCOUNTS = "accounts_json"
        private const val KEY_SELECTED = "selected_student_no"
        private const val DEFAULT_TARGET = 50
    }
}
