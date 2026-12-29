package com.buct.course.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.buct.course.BuildConfig
import com.buct.course.demo.DemoData
import com.buct.course.manager.SyncSettings
import com.buct.course.manager.UserManager
import com.buct.course.schedule.ScheduleCacheStore
import com.buct.course.ui.screen.HomeworkScreen
import com.buct.course.toolbox.homework.HomeworkSnapshot
import com.buct.course.toolbox.homework.HomeworkStore
import com.buct.course.toolbox.homework.TheolCourseCard
import com.buct.course.toolbox.theol.*
import com.buct.course.ui.screen.TheolBrowserState
import com.buct.course.ui.screen.TheolCourseDetail
import com.buct.course.ui.screen.TheolCourseSummaryCard
import com.buct.course.ui.theme.CourseSelectorTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** 合成课堂和本地回调，仅在预览包运行，不打开学校网页。 */
class TheolTeacherDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun previewOnly() = assumeTrue(BuildConfig.UI_PREVIEW)

    private val rooms = listOf("甲老师", "乙老师").mapIndexed { index, name ->
        TheolCourseInfo((index + 1).toString(), "物理实验", "homework", "", name)
    }
    private val card = TheolCourseCard(
        scheduleName = "物理实验",
        scheduleTeacher = "甲老师",
        classrooms = rooms,
        homeworks = rooms.flatMapIndexed { index, room ->
            (1..(4 + 2 * index)).map {
                TheolHomeworkItem("$it", room.lid, room.courseName, "练习 $it", "", publisher = "助教",
                    hasResult = true, detailHref = "preview/task/$it", submitHref = "preview/never-open")
            }
        },
        tests = rooms.map { TheolTestItem("1", it.lid, it.courseName, "小测", "", "", hasResult = true,
            resultHref = "preview/test", testUrl = "preview/list") },
        resourcePages = rooms.map {
            TheolResourcePage(it.lid, it.courseName, "", "",
                listOf(TheolResourceItem("1", "实验讲义", false, "preview/document")))
        }
    )

    @Test fun homeworkHomeOpensBothTeachersOfflineAndKeepsSelectionAfterReconnect() {
        val ctx = compose.activity
        val user = UserManager.getInstance().apply { init(ctx); startDemoSession(DemoData.school()) }
        val account = user.currentAccountStorageKey
        val school = DemoData.SCHOOL_ID
        val schedule = ctx.getSharedPreferences("schedule_cache", Context.MODE_PRIVATE)
        val term = ScheduleCacheStore(null, schedule).currentTerm(account, school)
        val homework = ctx.getSharedPreferences("homework_$account", Context.MODE_PRIVATE)
        val previews = ctx.getSharedPreferences("toolbox_previews_v1", Context.MODE_PRIVATE)
        val scheduleKey = "schedule_${account}_${school}_${term.id}"
        val previewKey = "preview_${user.currentAccountKey}"
        val wasEnabled = SyncSettings.enabled(ctx)
        val originalSchedule = schedule.getString(scheduleKey, null)
        val originalSnapshot = homework.getString("snapshot.v1", null)
        val originalPreview = previews.getString(previewKey, null)
        val visible = mutableStateOf(true)
        var requests = 0
        try {
            SyncSettings.setEnabled(ctx, false)
            schedule.edit().putString(scheduleKey,
                """{"kbList":[{"kcmc":"物理实验","xm":"甲老师","xqj":1,"jcs":"1-2"}]}""").apply()
            HomeworkStore(ctx, account).saveSnapshot(HomeworkSnapshot(
                homeworks = card.homeworks, tests = card.tests,
                syncedAt = System.currentTimeMillis(), parserVersion = TheolParser.PARSER_VERSION,
                courseTeachers = rooms.associate { it.lid to it.teacher },
                courseNames = rooms.associate { it.lid to it.courseName }
            ))
            compose.setContent {
                CourseSelectorTheme {
                    if (visible.value) HomeworkScreen(onBack = { fail("unexpected exit") }) { lessons, _, onCourse ->
                        requests++
                        assertEquals("物理实验", lessons.single().name)
                        val updated = card.copy(classrooms = rooms.reversed(), resourcePages = rooms.map {
                            TheolResourcePage(it.lid, it.courseName, "", "", listOf(
                                TheolResourceItem("1", "${it.teacher}的讲义", false, "preview/document")
                            ))
                        })
                        onCourse(updated)
                        Result.success(listOf(updated))
                    }
                }
            }
            compose.onNodeWithText("作业与测验").assertIsDisplayed()
            compose.onNodeWithText("在线同步已关闭，显示本机记录").assertExists()
            compose.onNodeWithText("补查全部课程").assertIsNotEnabled()
            compose.onNodeWithText("课程").performScrollTo().performClick()
            compose.onNodeWithText("刷新").assertIsNotEnabled()
            compose.onNodeWithText("甲老师").performScrollTo().performClick()
            compose.onNodeWithText("正在显示本机记录").assertExists()
            compose.onAllNodesWithText("物理实验 · 甲老师").assertCountEquals(4)
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithText("乙老师").performScrollTo().performClick()
            compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
            compose.onNodeWithText("资料").performClick()
            compose.onNodeWithText("课程资料需要联网后刷新。").assertExists()
            compose.runOnIdle {
                assertEquals(0, requests)
                SyncSettings.setEnabled(ctx, true)
            }
            compose.onNodeWithText("乙老师的讲义").assertExists()
            compose.onNodeWithText("甲老师的讲义").assertDoesNotExist()
            compose.onNodeWithText("作业 6").performClick()
            compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
            compose.onNodeWithText("物理实验 · 甲老师").assertDoesNotExist()
            compose.runOnIdle { assertEquals(1, requests) }
        } finally {
            visible.value = false
            compose.waitForIdle()
            SyncSettings.setEnabled(ctx, wasEnabled)
            schedule.edit().putString(scheduleKey, originalSchedule).apply()
            homework.edit().putString("snapshot.v1", originalSnapshot).apply()
            previews.edit().putString(previewKey, originalPreview).apply()
        }
    }

    @Test fun selectAnInstructorThenSwitchAcrossAllThreeSections() {
        val state = TheolBrowserState()
        val opened = mutableStateOf<Triple<String, String, String>?>(null)
        compose.setContent {
            CourseSelectorTheme {
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (state.selected == null) {
                        TheolCourseSummaryCard(card) { state.open(card, it) }
                    } else if (opened.value == null) {
                        TheolCourseDetail(state) { title, url, lid -> opened.value = Triple(title, url, lid) }
                    }
                }
            }
        }
        compose.onNodeWithText("按主讲教师查看").assertIsDisplayed()
        compose.onNodeWithText("甲老师").assertIsDisplayed()
        compose.onNodeWithText("4 项作业").assertIsDisplayed()
        compose.onNodeWithText("6 项作业").assertIsDisplayed()
        compose.onNodeWithText("查看全部 · 10 项作业").assertExists()
        compose.onNodeWithText("乙老师").performClick()
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
        compose.onNodeWithText("物理实验 · 甲老师").assertDoesNotExist()
        compose.onAllNodesWithText("查看作业")[0].performClick()
        compose.runOnIdle {
            assertEquals(Triple("物理实验 · 乙老师", "preview/task/1", "2"), opened.value)
            opened.value = null
        }
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
        compose.onNodeWithText("甲老师").performClick()
        compose.onAllNodesWithText("物理实验 · 甲老师").assertCountEquals(4)
        compose.onNodeWithText("测验 1").performClick()
        compose.onNodeWithText("查看结果").performClick()
        compose.runOnIdle {
            assertEquals(Triple("物理实验 · 甲老师", "preview/test", "1"), opened.value)
            opened.value = null
        }
        compose.onNodeWithText("资料 1").performClick()
        compose.onNodeWithText("乙老师").performClick()
        compose.onNodeWithText("实验讲义").performClick()
        compose.runOnIdle {
            assertEquals(Triple("实验讲义 · 乙老师", "preview/document", "2"), opened.value)
            opened.value = null
        }
        compose.onNodeWithText("全部课堂").performClick()
        compose.onAllNodesWithText("实验讲义").assertCountEquals(2)
        compose.onNodeWithText("作业 10").performClick()
        compose.onAllNodesWithText("物理实验 · 甲老师").assertCountEquals(4)
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
    }

    @Test fun cachedSelectionSurvivesRefreshAndKeepsItsOwnTeacherOnANarrowDisplay() {
        val state = TheolBrowserState()
        val cached = card.copy(cachedOnly = true, resourcePages = emptyList())
        val dark = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (dark.value) 1.4f else 1f)) {
                CourseSelectorTheme(darkTheme = dark.value) {
                    Column(
                        modifier = Modifier.requiredWidth(320.dp).background(MaterialTheme.colorScheme.background)
                            .testTag("teacher-frame").verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (state.selected == null) TheolCourseSummaryCard(card) { state.open(cached, it) }
                        else TheolCourseDetail(state) { _, _, _ -> fail("unexpected navigation") }
                    }
                }
            }
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark.value = night }
            val teacher = compose.onNodeWithText("乙老师", useUnmergedTree = true)
            val count = compose.onNodeWithText("6 项作业", useUnmergedTree = true)
            teacher.assertIsDisplayed()
            count.assertIsDisplayed()
            assertTrue(teacher.fetchSemanticsNode().boundsInRoot.right <= count.fetchSemanticsNode().boundsInRoot.left)
            assertTrue(teacher.fetchSemanticsNode().boundsInRoot.height < count.fetchSemanticsNode().boundsInRoot.height * 1.5f)
            capture(if (night) "dark-large" else "light")
        }
        compose.onNodeWithText("乙老师").performClick()
        compose.onNodeWithText("正在显示本机记录").assertIsDisplayed()
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
        compose.onNodeWithText("资料").performClick()
        compose.onNodeWithText("课程资料需要联网后刷新。").assertIsDisplayed()
        compose.runOnIdle { state.show(listOf(card.copy(classrooms = rooms.reversed()))) }
        compose.onNodeWithText("实验讲义").assertExists()
        compose.runOnIdle { assertEquals("2", state.lid); assertEquals(2, state.tab) }
        compose.onNodeWithText("作业 6").performClick()
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
        capture("detail")
        compose.runOnIdle { state.show(listOf(card.copy(classrooms = rooms.take(1)))) }
        compose.onNodeWithText("当前课堂已变更，请返回课程列表重新选择。").assertExists()
        compose.onNodeWithText("物理实验 · 甲老师").assertDoesNotExist()
    }

    private fun capture(name: String) {
        // 等待主题切换后的实际绘制帧。只复制当前演示窗口内的课堂区域。
        val node = compose.onNodeWithTag("teacher-frame").assertIsDisplayed()
        val image = if (Build.VERSION.SDK_INT >= 26) captureWindow(node, name) else node.captureToImage().asAndroidBitmap()
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "teacher-validation")
        folder.mkdirs()
        File(folder, "$name.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
    }

    @androidx.annotation.RequiresApi(26)
    private fun captureWindow(node: SemanticsNodeInteraction, name: String): Bitmap {
        val bounds = node.fetchSemanticsNode().boundsInWindow
        val region = Rect(bounds.left.roundToInt(), bounds.top.roundToInt(),
            bounds.right.roundToInt(), bounds.bottom.roundToInt())
        val image = Bitmap.createBitmap(region.width(), region.height(), Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        val window = compose.activity.window
        compose.runOnIdle {
            val view = window.decorView
            view.postInvalidateOnAnimation()
            view.postOnAnimation {
                view.postOnAnimation {
                    PixelCopy.request(window, region, image, {
                        result = it
                        ready.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
            }
        }
        assertTrue("No rendered frame for $name", ready.await(15, TimeUnit.SECONDS))
        assertEquals("Window capture failed for $name", PixelCopy.SUCCESS, result)
        return image
    }

    @Test fun partialDirectoryNeverReplacesCachedTeacherWithFirstOnlineClassroom() {
        val state = TheolBrowserState()
        val partial = card.copy(partialCatalog = true, cachedLids = setOf("2"),
            resourcePages = card.resourcePages.filter { it.lid == "1" })
        state.show(listOf(partial))
        compose.setContent {
            CourseSelectorTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (state.selected == null) {
                        state.cards.forEach { item -> TheolCourseSummaryCard(item) { state.open(item, it) } }
                    } else TheolCourseDetail(state) { _, _, _ -> fail("unexpected navigation") }
                }
            }
        }
        compose.onNodeWithText("上次同步 · 6 项作业").assertExists()
        compose.onNodeWithText("乙老师").performScrollTo().performClick()
        compose.onAllNodesWithText("物理实验 · 乙老师").assertCountEquals(6)
        compose.onNodeWithText("正在显示本机记录").assertExists()
        compose.onNodeWithText("资料").performClick()
        compose.onNodeWithText("本次未读取到该课堂的资料，请稍后刷新。").assertExists()
        compose.onNodeWithText("实验讲义").assertDoesNotExist()
        compose.onNodeWithText("甲老师").performClick()
        compose.onNodeWithText("实验讲义").assertExists()
        compose.runOnIdle { state.show(emptyList()) }
        compose.onNodeWithText("实验讲义").assertDoesNotExist()
        compose.runOnIdle { assertNull(state.selected); assertNull(state.lid) }
    }

    @Test fun oldSnapshotsAndDistinctAccountsDoNotBorrowAnInstructor() {
        val ctx = compose.activity
        val ids = listOf("preview-teacher-a", "preview-teacher-b")
        val prefs = ids.map { ctx.getSharedPreferences("homework_$it", Context.MODE_PRIVATE) }
        try {
            val first = HomeworkStore(ctx, ids[0])
            val other = HomeworkStore(ctx, ids[1])
            val snapshot = HomeworkSnapshot(homeworks = card.homeworks, tests = card.tests,
                courseTeachers = rooms.associate { it.lid to it.teacher },
                courseNames = rooms.associate { it.lid to it.courseName }, unbuiltLids = setOf("3"))
            first.saveSnapshot(snapshot)
            assertEquals(snapshot, first.readSnapshot())
            other.saveSnapshot(snapshot.copy(courseTeachers = mapOf("1" to "丙老师")))
            assertEquals("甲老师", first.readSnapshot().courseTeachers["1"])
            assertEquals("丙老师", other.readSnapshot().courseTeachers["1"])
            val old = org.json.JSONObject(prefs[0].getString("snapshot.v1", "{}")!!)
            old.remove("courseTeachers")
            old.remove("courseNames")
            old.remove("unbuiltLids")
            prefs[0].edit().putString("snapshot.v1", old.toString()).apply()
            assertEquals(snapshot.copy(courseTeachers = emptyMap(), courseNames = emptyMap(), unbuiltLids = emptySet()), first.readSnapshot())
        } finally {
            prefs.forEach { it.edit().clear().apply() }
        }
    }
}
