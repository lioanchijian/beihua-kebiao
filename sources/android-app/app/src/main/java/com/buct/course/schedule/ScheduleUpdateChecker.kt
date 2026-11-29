package com.buct.course.schedule

import android.content.Context
import com.buct.course.academic.AcademicStudyBridge
import com.buct.course.manager.UserManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 教务通知刷新后的课表更新检查：
 * - 有新的调停补课通知时，真正去教务拉一次课表并与本地比对；
 * - 没有新通知时只推进本地检查时间，不重复拉课表；
 * - 拉到相同内容时保留本地文件，只更新“最近检查/同步”时间。
 */
internal object ScheduleUpdateChecker {

    data class Result(
        val checkedRemote: Boolean,
        val changed: Boolean,
        val error: String? = null
    )

    suspend fun check(
        context: Context,
        forceRemote: Boolean
    ): Result = withContext(Dispatchers.IO) {
        val user = UserManager.getInstance().apply { init(context.applicationContext) }
        val school = user.currentSchool ?: return@withContext Result(false, false, "未登录学校")
        val account = user.currentAccountStorageKey
        if (account.isBlank()) return@withContext Result(false, false, "未登录账号")

        val store = ScheduleCacheStore(
            context.applicationContext,
            context.applicationContext.getSharedPreferences("schedule_cache", Context.MODE_PRIVATE)
        )
        val term = store.currentTerm(account, school.id)
        if (!forceRemote) {
            store.touch(account, school.id, term.id)
            return@withContext Result(checkedRemote = false, changed = false)
        }
        return@withContext try {
            val loaded = store.load(account, school.id, term, forceRefresh = true) {
                AcademicStudyBridge.reader(school, account)
            }
            store.save(account, school.id, loaded)
            Result(checkedRemote = true, changed = loaded.remoteChanged)
        } catch (e: Exception) {
            Result(checkedRemote = false, changed = false, error = e.message ?: "课表检查失败")
        }
    }
}
