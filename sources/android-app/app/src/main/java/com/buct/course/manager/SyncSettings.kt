package com.buct.course.manager

import android.content.Context
import android.content.SharedPreferences

/**
 * 在线同步开关：默认开启。
 * 关闭时 App 只使用本地文件数据，不自动联网拉取，避免顶掉电脑/其他端的教务会话；
 * 打开后进入相应页面会自动从官网拉取最新数据并覆盖本地旧数据（用户自定义课程保留）。
 */
object SyncSettings {
    private const val PREFS = "sync_prefs"
    private const val KEY_ENABLED = "online_sync_enabled"

    // 供主界面的保活任务直接观察，关闭在线同步时立即停掉轮询。
    private val inProcess = androidx.compose.runtime.mutableStateOf<Boolean?>(null)

    fun enabled(context: Context): Boolean =
        inProcess.value ?: prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
        inProcess.value = value
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
