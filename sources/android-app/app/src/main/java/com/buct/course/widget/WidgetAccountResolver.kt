package com.buct.course.widget

import android.content.Context
import com.buct.course.manager.UserManager

/**
 * 小组件实例的账号 → 学校解析。
 *
 * 旧实现直接用当前登录学校的 id 拼缓存 key：同校多账号没问题，
 * 但实例选了一个其他学校的账号时会读错 `schedule_<account>_<school>`。
 * 这里优先用实例所选账号自己的 schoolId，只有跟随当前账号时才回落到当前学校。
 */
object WidgetAccountResolver {

    fun schoolIdFor(context: Context, accountKey: String?): String {
        val userManager = UserManager.getInstance().apply { init(context) }
        val selectedSchoolId = accountKey
            ?.takeIf { it.isNotBlank() }
            ?.let { key -> userManager.savedAccounts.firstOrNull { it.key == key }?.schoolId }
            ?.takeIf { it.isNotBlank() }
        return selectedSchoolId
            ?: userManager.currentSchool?.id?.takeIf { it.isNotBlank() }
            ?: "buct"
    }
}
