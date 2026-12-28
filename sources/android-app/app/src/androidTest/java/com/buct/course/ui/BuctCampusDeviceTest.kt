package com.buct.course.ui

import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.buct.course.ui.system.LiquidSwitch
import com.buct.course.ui.system.LiquidSlider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.buct.course.BuildConfig
import com.buct.course.MainActivity
import com.buct.course.manager.BottomNavPreferences
import com.buct.course.manager.StartupPage
import com.buct.course.schedule.CourseReminderNavigation
import com.buct.course.service.GradeAlerts
import com.buct.course.ui.screen.*
import com.buct.course.ui.theme.CourseSelectorTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class BuctCampusDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun switcherShowsEachAccountNameNextToItsOwnIdAndSelectsItsKey() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val accounts = listOf("示例甲", "示例乙").mapIndexed { index, name ->
            com.buct.course.manager.UserManager.AccountRecord().apply {
                studentId = "demo-${index + 1}"
                key = "buct::$studentId"
                studentName = name
                schoolName = "示例学校"
            }
        }
        var current by mutableStateOf(accounts.first().key)
        compose.setContent {
            CourseSelectorTheme {
                AccountSwitcherDialog(accounts, current, { current = it }, {}, {})
            }
        }
        accounts.forEach { account ->
            compose.onNode(hasText(account.studentName) and hasText("${account.studentId} · 示例学校")).assertIsDisplayed()
        }
        compose.onNodeWithText("示例乙").performClick()
        compose.runOnIdle { assertEquals(accounts.last().key, current) }
        compose.onNode(hasText("示例乙") and hasContentDescription("当前账号")).assertExists()
        compose.onNodeWithText("示例甲").performClick()
        compose.runOnIdle { assertEquals(accounts.first().key, current) }
    }

    @Test fun glassPresetsKeepEveryDigitAndUnitVisibleAtLargeFontSizes() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        var scale by mutableFloatStateOf(1f)
        var labels by mutableStateOf(listOf("85%", "100%", "110%", "120%", "130%"))
        var selected by mutableIntStateOf(0)
        compose.setContent {
            CourseSelectorTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(228.dp)) { SettingsPresets(labels, selected) { selected = it } }
                }
            }
        }
        for (options in listOf(labels, listOf("32", "48", "64", "80", "96", "104", "112"),
            listOf("小", "较小", "标准", "较大", "大"))) {
            for (font in listOf(1f, 1.3f, 1.6f)) {
                compose.runOnIdle { labels = options; scale = font; selected = 0 }
                compose.onNodeWithText(options.last()).performClick().assertIsSelected()
                options.forEach { label ->
                    val results = mutableListOf<TextLayoutResult>()
                    compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                    val result = results.single()
                    assertFalse("截断 $label / $font size=${result.size} bounds=${result.layoutInput.constraints} " +
                        "height=${result.multiParagraph.height} width=${result.multiParagraph.maxIntrinsicWidth} " +
                        "didOverflowWidth=${result.didOverflowWidth} end=${result.getLineEnd(0)}", result.hasVisualOverflow)
                }
            }
        }
    }

    @Test fun fontSliderPreviewsDuringDragAndSavesOnceOnRelease() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        var value by mutableFloatStateOf(1f)
        var changes = 0
        val saved = mutableListOf<Float>()
        compose.setContent {
            CourseSelectorTheme {
                LiquidSlider(
                    value = { value }, onValueChange = { value = it; changes++ },
                    valueRange = 0.85f..1.30f,
                    trackBrush = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Blue),
                    modifier = Modifier.width(if (value < 1f) 252.dp else 268.dp).testTag("scale-control"),
                    onValueChangeFinished = { saved += value }
                )
            }
        }
        val control = compose.onNodeWithTag("scale-control")
        control.performTouchInput { down(androidx.compose.ui.geometry.Offset(2f, centerY)) }
        compose.runOnIdle {
            assertEquals(0.85f, value, 0.01f)
            assertTrue(saved.isEmpty())
        }
        control.performTouchInput { moveTo(center); moveTo(androidx.compose.ui.geometry.Offset(width - 2f, centerY)); up() }
        compose.runOnIdle {
            assertTrue(changes > 1)
            assertEquals(1, saved.size)
            assertEquals(1.3f, saved.first(), 0.01f)
        }
        control.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { change -> change(1f) }
        compose.runOnIdle {
            assertEquals(2, saved.size)
            assertEquals(1f, saved.last(), 0.001f)
        }
    }

    @Test fun glassSwitchRespondsToTheWholeTrackDragAndDisabledState() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        var active by mutableStateOf(true)
        var calls = 0
        compose.setContent {
            CourseSelectorTheme {
                var checked by remember { mutableStateOf(false) }
                LiquidSwitch(checked, { checked = it; calls++ }, Modifier.testTag("glass-switch"), enabled = active)
            }
        }
        val item = compose.onNodeWithTag("glass-switch")
        item.assertIsOff().performTouchInput { click(androidx.compose.ui.geometry.Offset(width - 3f, centerY)) }
        item.assertIsOn().performTouchInput { click(androidx.compose.ui.geometry.Offset(3f, centerY)) }
        item.assertIsOff().performTouchInput { swipeRight() }
        item.assertIsOn().performTouchInput { swipeLeft() }
        item.assertIsOff().performTouchInput { swipeUp() }
        item.assertIsOff()
        item.performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(2f, 1f))
            up()
        }
        item.assertIsOn().performTouchInput { click(center) }
        compose.runOnIdle { active = false }
        item.assertIsNotEnabled().performTouchInput { click(center) }
        item.assertIsOff()
        compose.runOnIdle { assertEquals(6, calls) }
    }

    @Test fun settingsRowsAndBothEndsOfTheTrackAreClickable() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        var notificationsAccepted = false
        var taps = 0
        compose.setContent {
            var online by remember { mutableStateOf(true) }
            var alerts by remember { mutableStateOf(false) }
            CourseSelectorTheme {
                androidx.compose.foundation.layout.Column {
                    SyncSettingsRows(online, { online = it; taps++ }, alerts,
                        { if (!it || notificationsAccepted) alerts = it; taps++ })
                }
            }
        }
        val sync = compose.onNodeWithTag("sync-setting")
        val alerts = compose.onNodeWithTag("alerts-setting")
        sync.assertIsOn().performTouchInput { click(center) }
        sync.assertIsOff().performTouchInput { click(androidx.compose.ui.geometry.Offset(width - 32.dp.toPx(), centerY)) }
        sync.assertIsOn()
        sync.performTouchInput { swipe(
            androidx.compose.ui.geometry.Offset(width - 22.dp.toPx(), centerY),
            androidx.compose.ui.geometry.Offset(width - 72.dp.toPx(), centerY)
        ) }
        sync.assertIsOff()
        sync.performTouchInput { click(androidx.compose.ui.geometry.Offset(width - 70.dp.toPx(), centerY)) }
        sync.assertIsOn()
        alerts.performTouchInput { click(androidx.compose.ui.geometry.Offset(width - 52.dp.toPx(), centerY)) }
        alerts.assertIsOff()
        compose.runOnIdle { notificationsAccepted = true }
        alerts.performTouchInput { click(androidx.compose.ui.geometry.Offset(width - 32.dp.toPx(), centerY)) }
        alerts.assertIsOn().performTouchInput { click(center) }
        alerts.assertIsOff()
        compose.runOnIdle { assertEquals(7, taps) }
    }

    @Test fun financeShowsSpecificReasonAndSearchesEveryRecord() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val base = com.buct.course.toolbox.finance.FinanceIncome(
            "2026", "9", "A", "补助", 101.0, 1.0, 100.0, "2026-09-25", "****6789",
            summary = "九月实验室助教补助", project = "秋季实验课", department = "示例教学部", note = "暑期补发"
        )
        val rows = listOf(base) + (1..85).map { base.copy(summary = "模拟记录$it", serialNo = "B$it") }
        val snapshot = com.buct.course.toolbox.finance.FinanceCache.Snapshot(null, rows, emptyList(), 0L)
        compose.setContent {
            var tab by remember { mutableIntStateOf(0) }
            CourseSelectorTheme { FinanceRecords(snapshot, tab, { tab = it }) }
        }
        val overview = compose.onNodeWithText("费用概览").fetchSemanticsNode().boundsInRoot
        val tabs = compose.onNodeWithTag("finance-tabs", true).fetchSemanticsNode().boundsInRoot
        assertTrue(overview.bottom <= tabs.top)
        compose.onNodeWithText("发放", true, true).performClick()
        val title = compose.onNodeWithText("九月实验室助教补助")
        title.performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("示例教学部").assertExists()
        compose.onNodeWithText("秋季实验课").assertExists()
        compose.onNodeWithText("暑期补发").assertExists()
        compose.onNodeWithText("****6789").assertExists()
        title.performClick()
        compose.onNodeWithText("示例教学部").assertDoesNotExist()
        val search = compose.onNodeWithTag("income-search")
        search.performScrollTo().performTextInput("B85")
        compose.onNodeWithText("模拟记录85").assertExists()
        title.assertDoesNotExist()
        search.performTextClearance()
        compose.onNodeWithTag("income-list").performScrollToNode(hasText("模拟记录85"))
        compose.onNodeWithText("模拟记录85").assertIsDisplayed()
    }

    @Test fun twoExamsScrollToLastPeriodAndBack() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val exams = listOf("数学", "物理").mapIndexed { i, name ->
            ExamItemUi(name, "2026-09-0${7+i} 09:00-11:00", "二教C-101", "18", "期末", "")
        }
        com.buct.course.manager.ScheduleSettingsManager.getInstance().init(compose.activity)
        compose.setContent {
            var week by remember { mutableIntStateOf(1) }
            CourseSelectorTheme {
                ScheduleScreen(week, listOf(ScheduleCourseUi("最后一节", "教师", "二教D-201",
                    3, 12, 12, "1-16周", androidx.compose.ui.graphics.Color.Blue, id = "last")),
                    false, onWeekChange = { week = it }, onCourseClick = {}, firstWeekDate = "2026-09-07", exams = exams)
            }
        }
        compose.onNodeWithText("数学", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("物理", useUnmergedTree = true).assertExists()
        val grid = compose.onNodeWithTag("schedule-grid-1", true)
        repeat(5) { grid.performTouchInput { swipeUp() } }
        compose.onNodeWithTag("schedule-course-last", true).assertIsDisplayed()
        grid.performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("schedule-grid-2", true).performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("schedule-course-last", true).assertIsDisplayed()
    }

}

/** 使用系统时钟运行 MainActivity，避免 Compose 测试规则暂停另一个 Activity 的动画与重组。 */
class GradeNotificationDeviceTest {
    @Test fun notificationOpensGrades() = openNotification(false)

    @Test fun warmNotificationTemporarilyShowsHiddenGrades() = openNotification(true)

    @Test fun deniedPermissionReportsNoDelivery() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val manager = context.getSystemService(NotificationManager::class.java)
        assumeTrue(!manager.areNotificationsEnabled())
        assertFalse(GradeAlerts.postNotification(context, 2))
        assertTrue(manager.activeNotifications.none { it.notification.channelId == "grade_publication" })
    }

    /** 外部测试在 instrumentation 进程结束后点击系统栏，确认是实际冷启动。 */
    @Test fun postForColdStart() {
        assumeTrue(BuildConfig.UI_PREVIEW && InstrumentationRegistry.getArguments().getString("cold") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertTrue(GradeAlerts.postNotification(context, 2))
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.openNotification()
        assertTrue(device.wait(Until.hasObject(By.textContains("有新成绩公布")), 8000))
    }

    private fun openNotification(warm: Boolean) {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val manager = context.getSystemService(NotificationManager::class.java)
        val originallyVisible = BottomNavPreferences.isVisible(StartupPage.Grades)
        val revision = CourseReminderNavigation.gradesRevision
        val config = Configurator.getInstance()
        val previousWait = config.waitForIdleTimeout
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun mainActivity(): MainActivity? {
            var activity: MainActivity? = null
            instrumentation.runOnMainSync {
                activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().singleOrNull()
            }
            return activity
        }
        var before: MainActivity? = null
        try {
            config.waitForIdleTimeout = 250
            if (warm) {
                InstrumentationRegistry.getInstrumentation().runOnMainSync { BottomNavPreferences.setVisible(StartupPage.Grades, false) }
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                assertTrue("主界面未启动", device.wait(Until.hasObject(By.text("设置")), 30000))
                assertFalse(device.hasObject(By.text("成绩")))
                before = requireNotNull(mainActivity())
            }
            assertTrue(GradeAlerts.postNotification(context, 2))
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (manager.activeNotifications.none { it.notification.channelId == "grade_publication" } &&
                SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            val alert = manager.activeNotifications.first { it.notification.channelId == "grade_publication" }
            assertEquals("有新成绩公布", alert.notification.extras.getString("android.title"))
            assertEquals("发现 2 门课程的新成绩，点击查看", alert.notification.extras.getString("android.text"))
            device.openNotification()
            val row = device.wait(Until.findObject(By.textContains("有新成绩公布")), 8000)
            assertNotNull("通知栏未找到成绩通知", row)
            row.click()
            assertTrue("通知未打开成绩页", device.wait(Until.hasObject(By.textContains("加权平均分")), 45000))
            assertEquals(revision + 1, CourseReminderNavigation.gradesRevision)
            if (warm) {
                assertSame("通知应交给已启动的主界面", before, mainActivity())
                assertTrue(device.hasObject(By.text("成绩")))
                assertFalse(BottomNavPreferences.isVisible(StartupPage.Grades))
                device.findObjects(By.text("设置")).maxBy { it.visibleCenter.y }.click()
                assertTrue("未切换到设置", device.wait(Until.hasObject(By.text("在线同步")), 20000))
                if (android.os.Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
                assertTrue("离开后未恢复隐藏", device.wait(Until.gone(By.text("成绩")), 10000))
                assertFalse(BottomNavPreferences.isVisible(StartupPage.Grades))
            }
        } finally {
            config.waitForIdleTimeout = previousWait
            if (warm) InstrumentationRegistry.getInstrumentation().runOnMainSync {
                BottomNavPreferences.setVisible(StartupPage.Grades, originallyVisible)
            }
            manager.activeNotifications.filter { it.notification.channelId == "grade_publication" }.forEach { manager.cancel(it.id) }
            device.executeShellCommand("cmd statusbar collapse")
        }
    }
}
