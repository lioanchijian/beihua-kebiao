package com.buct.course.manager

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.buct.course.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** 仅演示包，使用独立的空偏好文件。测试身份和会话均为本地占位数据。 */
class UserManagerAccountsDeviceTest {
    private val files = mutableSetOf<String>()
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) =
            baseContext.getSharedPreferences("test_identity_$name".also { files.add(it) }, mode)
    }
    private val prefs get() = context.getSharedPreferences("course_selector_prefs", Context.MODE_PRIVATE)

    @Before fun setup() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        prefs.edit().clear().commit()
        StudentLimitManager.clearRecords(context)
    }

    @After fun cleanup() {
        files.forEach { context.baseContext.deleteSharedPreferences(it) }
    }

    // 重新实例化以验证冷启动恢复，不修改运行中应用的单例。
    private fun reopen() = UserManager::class.java.getDeclaredConstructor()
        .apply { isAccessible = true }.newInstance().apply { init(context) }

    @Test fun consecutiveLoginsSwitchRenewAndReopenKeepEachIdentity() {
        val user = reopen()
        val school = user.getSchoolById("buct")
        assertTrue(user.saveValidatedLogin(school, "101", "示例甲", "demo=a", "101", ""))
        val before = user.sessionState.token
        assertTrue(user.saveValidatedLogin(school, "202", "示例乙", "demo=b", "202", ""))
        assertNull(user.saveCookieIfCurrent(before, "demo=late"))
        assertEquals(2, user.savedAccounts.size)
        assertTrue(user.switchToAccount("buct::101"))
        assertEquals("示例甲", user.studentName)
        assertEquals("101", user.studentId)
        assertTrue(user.savedCookie == "demo=a")
        assertNotNull(user.saveCookieIfCurrent(user.sessionState.token, "demo=renewed"))
        val next = reopen()
        assertEquals("示例甲", next.studentName)
        assertTrue(next.savedCookie == "demo=renewed")
        assertTrue(next.switchToAccount("buct::202"))
        assertEquals("示例乙", next.studentName)
        assertEquals("202", next.studentId)
        assertTrue(next.savedCookie == "demo=b")
        assertTrue(next.saveValidatedLogin(school, "303", "示例乙", "demo=c", null, null))
        assertTrue(next.saveValidatedLogin(next.getSchoolById("buct_yjs"), "101", "示例丙", "demo=d", "101", ""))
        assertFalse(next.saveValidatedLogin(school, "101", "无效", "", "101", ""))
        assertEquals("示例丙", next.studentName)
        val records = reopen().savedAccounts.associate { it.key to it.displayName }
        assertEquals(mapOf("buct::101" to "示例甲", "buct::202" to "示例乙",
            "buct::303" to "示例乙", "buct_yjs::101" to "示例丙"), records)
    }

    @Test fun legacyCopiesAreRepairedOnlyFromTheOriginalSchoolAndAccountKey() {
        StudentLimitManager.recordStudent(context, "buct_yjs", "研究生", "另一个人", "101")
        StudentLimitManager.recordStudent(context, "buct", "本科", "示例甲", "101")
        StudentLimitManager.recordStudent(context, "buct", "本科", "示例乙", "202")
        fun copied(id: String) = JSONObject().put("schoolId", "buct").put("key", "buct::$id")
            .put("username", id).put("studentId", "202").put("studentName", "示例乙")
            .put("loginMode", "password").put("cookie", "demo=$id").put("cookieSaveTime", 1L)
        val rows = JSONArray().put(copied("101")).put(copied("202")).put(copied("404"))
        prefs.edit().putString("saved_accounts", rows.toString())
            .putString("current_school_id", "buct").putString("current_account_key", "buct::101")
            .putString("saved_username", "101").putString("student_name", "示例乙")
            .putString("student_id", "202").putString("login_mode", "password").commit()
        val user = reopen()
        assertEquals("101", user.studentId)
        assertEquals("示例甲", user.studentName)
        assertEquals("示例甲", prefs.getString("student_name", ""))
        assertEquals("101", prefs.getString("student_id", ""))
        val records = user.savedAccounts.associateBy { it.key }
        assertEquals("示例甲", records.getValue("buct::101").displayName)
        assertEquals("示例乙", records.getValue("buct::202").displayName)
        assertEquals("404", records.getValue("buct::404").displayName)
        assertTrue(records.values.all { it.cookie == "demo=${it.username}" && it.cookieSaveTime == 1L })
        assertTrue(user.saveValidatedLogin(user.currentSchool, "101", "新名字", "demo=new", "101", ""))
        assertEquals("新名字", reopen().studentName)
    }
}
