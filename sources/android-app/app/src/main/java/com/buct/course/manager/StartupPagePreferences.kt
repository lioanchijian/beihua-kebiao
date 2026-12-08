package com.buct.course.manager

import android.content.Context
import android.content.SharedPreferences

enum class StartupPage(val route: String, val label: String) {
    Toolbox("toolbox", "工具箱"),
    Schedule("schedule", "课表"),
    Friends("friends", "好友"),
    Grades("grades", "成绩"),
    Settings("settings", "设置");

    companion object {
        fun decode(value: String?): StartupPage {
            // 老配置：课程 / 抢课都落到工具箱里的「课程与抢课」入口
            if (value == "courses" || value == "grab") return Toolbox
            return entries.firstOrNull { it.route == value } ?: Schedule
        }
    }
}

/** App preference shared across accounts; activity restoration still retains its current page. */
class StartupPagePreferences(private val preferences: SharedPreferences) {
    fun read(): StartupPage = StartupPage.decode(runCatching { preferences.getString(KEY, null) }.getOrNull())

    fun write(page: StartupPage) {
        preferences.edit().putString(KEY, page.route).apply()
    }

    companion object {
        private const val KEY = "startup_page"
        fun from(context: Context) = StartupPagePreferences(context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE))
    }
}
