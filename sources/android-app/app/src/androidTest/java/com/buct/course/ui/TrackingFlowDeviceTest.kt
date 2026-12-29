package com.buct.course.ui

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.buct.course.BuildConfig
import com.buct.course.academic.AcademicGrabScheduler
import com.buct.course.demo.DemoData
import com.buct.course.manager.TrackedCourse
import com.buct.course.manager.UserManager
import com.buct.course.receiver.GrabAlarmReceiver
import com.buct.course.ui.route.CourseSectionRoute
import com.buct.course.ui.screen.CourseListScreen
import com.buct.course.ui.screen.GrabProScreen
import com.buct.course.ui.theme.CourseSelectorTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 只在独立演示包运行。计数回调替代服务，不注册闹钟，不向学校提交请求。 */
class TrackingFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun previewOnly() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        DemoData.resetSession()
    }

    @Test fun fullClassCanBeTrackedWithoutSelectingOrAddingToQueue() {
        val row = DemoData.availableCourses().first { it.courseId == "DES116" }
        val target = mutableStateOf<TrackedCourse?>(null)
        var opened = 0
        compose.setContent {
            CourseSelectorTheme {
                CourseListScreen(
                    courses = listOf(row), isLoading = false, isDetailsReady = true,
                    onSearch = {}, onRefresh = {}, onCourseSelect = { fail("unexpected selection") },
                    onAutoGrab = { fail("unexpected task") }, onAddToQueue = { fail("unexpected queue") },
                    onSetFuzzyMatchTarget = { id, name, round, category ->
                        target.value = TrackedCourse(id, name, round, category)
                    },
                    trackedCourse = target.value, onOpenWorkbench = { opened++ }
                )
            }
        }
        compose.onNodeWithText("已满").assertIsDisplayed()
        compose.onNodeWithTag("track-course-DES116").performClick()
        compose.onNodeWithText("已跟踪").assertExists()
        compose.onNodeWithText("已跟踪 · 交互设计基础").assertIsDisplayed()
        compose.runOnIdle { assertTrue(target.value!!.matches(row)); assertEquals(0, opened) }
        compose.onNodeWithTag("course-tracking-summary").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun trackedCourseSurvivesTimingWithoutAnyQueue() {
        val timed = mutableStateOf(false)
        val pending = mutableStateOf(false)
        var starts = 0
        var creates = 0
        var opens = 0
        compose.setContent {
            CourseSelectorTheme {
                GrabProScreen(false, 0, 0, 0, null, null, "", "1500", {}, "100", {},
                    onStart = { fail("unexpected queue") }, onStop = {}, onClearLog = {},
                    isFuzzyMatchMode = true, fuzzyMatchTarget = "工程软件应用", onFuzzyMatchModeChange = {},
                    onStartFuzzyMatch = { starts++ }, onClearFuzzyMatchTarget = {},
                    onBrowseCourses = {}, showScheduleWarning = false, isScheduledMode = timed.value,
                    onScheduledModeChange = { timed.value = it }, onPickDateTime = { opens++ },
                    scheduledDateTime = "2027/01/04 12:30", hasScheduledTask = pending.value,
                    onScheduledStart = { creates++; pending.value = true },
                    onCancelScheduledTask = { pending.value = false })
            }
        }
        compose.onNodeWithText("等待添加").assertDoesNotExist()
        compose.onNodeWithText("队列为空").assertDoesNotExist()
        compose.onNodeWithText("准备就绪").assertExists()
        compose.onNodeWithContentDescription("开始监控").assertIsEnabled()
        compose.onNodeWithTag("task-mode-timing").performClick()
        compose.onNodeWithText("添加你的第一门课程").assertDoesNotExist()
        compose.onNodeWithText("队列为空").assertDoesNotExist()
        compose.onNodeWithTag("tracking-target").performScrollTo()
        compose.onNode(hasText("工程软件应用") and hasAnyAncestor(hasTestTag("tracking-target"))).assertExists()
        compose.onNodeWithContentDescription("模糊监控").assertIsEnabled()
        compose.runOnIdle { assertEquals(1, opens); assertEquals(0, creates); assertEquals(0, starts) }
        compose.onNodeWithContentDescription("创建定时任务").performClick()
        compose.onNodeWithTag("task-mode-timing").assertIsNotEnabled()
        compose.onNodeWithContentDescription("精确执行").assertIsNotEnabled()
        compose.onNodeWithText("取消跟踪").assertIsNotEnabled()
        compose.onNodeWithContentDescription("取消定时任务").performClick()
        compose.onNodeWithTag("task-cancel-timing").performClick()
        compose.onNodeWithContentDescription("开始监控").performClick()
        compose.runOnIdle { assertEquals(1, starts); assertEquals(1, creates); assertFalse(pending.value) }
    }

    @Test fun fullDemoRouteKeepsTargetSeparateFromQueueAndRequiresConfirmation() {
        val user = UserManager.getInstance()
        user.init(compose.activity.applicationContext)
        user.startDemoSession(DemoData.school())
        user.sessionState.replace(DemoData.ACCOUNT_KEY)
        val queueBefore = DemoData.grabQueue().map { it.classId }
        compose.setContent { CourseSelectorTheme { CourseSectionRoute() } }
        compose.waitUntil(8_000) { compose.onAllNodesWithTag("track-course-CS204").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("track-course-CS204").performClick()
        compose.onNodeWithTag("course-tracking-summary").performClick()
        compose.onNodeWithTag("tracking-target").assertIsDisplayed()
        compose.onNodeWithContentDescription("开始监控").performClick()
        compose.onNodeWithText("开始监控？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithContentDescription("开始监控").assertIsEnabled()
        compose.onNodeWithText("切换到教学班队列（${queueBefore.size}）").performScrollTo().performClick()
        compose.onNodeWithText("课程队列").assertExists()
        compose.onNodeWithTag("show-tracking-target").performClick()
        compose.onNodeWithText("去选课页更换").performScrollTo().performClick()
        compose.onNodeWithTag("track-course-AI310").performScrollTo().performClick()
        compose.onNodeWithText("更换跟踪课程？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("已跟踪 · 数据结构与算法").assertExists()
        compose.onNodeWithTag("track-course-AI310").performClick()
        compose.onNodeWithText("更换").performClick()
        compose.onNodeWithText("已跟踪 · 人工智能导论").assertExists()
        compose.onNodeWithTag("course-tracking-summary").performClick()
        compose.onNodeWithText("取消跟踪").performClick()
        compose.onNodeWithTag("show-tracking-target").assertDoesNotExist()
        compose.runOnIdle {
            assertNull(DemoData.trackedCourse)
            assertEquals(queueBefore, DemoData.grabQueue().map { it.classId })
        }
    }

    @Test fun noTargetCannotStartUnrelatedQueueWhileTracking() {
        var browse = 0
        compose.setContent {
            CourseSelectorTheme {
                GrabProScreen(false, 0, 0, 0, "另一门课", null, "", "1500", {}, "100", {},
                    onStart = { fail("unexpected queue") }, onStop = {}, onClearLog = {},
                    queue = DemoData.grabQueue(), isFuzzyMatchMode = true, onFuzzyMatchModeChange = {},
                    onBrowseCourses = { browse++ }, onStartFuzzyMatch = { fail("unexpected monitor") })
            }
        }
        compose.onNodeWithContentDescription("开始监控").assertIsNotEnabled()
        compose.onNodeWithText("去选课页").performClick()
        compose.runOnIdle { assertEquals(1, browse) }
    }

    @Test fun cancelledReplacedAndDuplicateAlarmsCannotConsumeANewTask() {
        val context = compose.activity.applicationContext
        val scheduler = AcademicGrabScheduler(context)
        val account = "preview-schedule-fixture"
        val prefs = context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE)
        val target = TrackedCourse("K1", "课程甲", "R2", "01")
        val alarm = Intent().putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, account)
            .putExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, 123L)
        GrabAlarmReceiver.putTracking(alarm, target)
        assertEquals(target, GrabAlarmReceiver.tracking(alarm))
        assertFalse(scheduler.consume(account, alarm))
        prefs.edit().putBoolean("has_scheduled_task_$account", true).putLong("scheduled_trigger_$account", 456L)
            .putBoolean("scheduled_tracking_$account", true).apply()
        try {
            assertFalse(scheduler.consume(account, alarm))
            val queue = Intent().putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, account)
                .putExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, 456L)
            assertFalse(scheduler.consume(account, queue))
            alarm.putExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, 456L)
            assertTrue(scheduler.consume(account, alarm))
            assertFalse(scheduler.consume(account, alarm))
        } finally {
            prefs.edit().remove("has_scheduled_task_$account").remove("scheduled_trigger_$account")
                .remove("scheduled_tracking_$account").apply()
        }
    }

    @Test fun sameMinuteReplacementRejectsStaleAlarmsAndKeepsLegacyQueuesCompatible() {
        val context = compose.activity.applicationContext
        val scheduler = AcademicGrabScheduler(context)
        val account = "preview-same-minute-fixture"
        val prefs = context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE)
        fun scheduledIntent() = Intent().putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, account)
            .putExtra(GrabAlarmReceiver.EXTRA_SCHEDULE_ID, "new")
            .putExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT, 123L)
        val legacy = Intent().putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, account)
        try {
            prefs.edit().putBoolean("has_scheduled_task_$account", true)
                .putString("scheduled_id_$account", "new")
                .putLong("scheduled_trigger_$account", 123L)
                .putBoolean("scheduled_tracking_$account", false).apply()
            assertFalse(scheduler.consume(account, scheduledIntent().putExtra(GrabAlarmReceiver.EXTRA_SCHEDULE_ID, "old")))
            assertFalse(scheduler.consume(account, scheduledIntent().putExtra(GrabAlarmReceiver.EXTRA_ACCOUNT_STORAGE_KEY, "other")))
            assertFalse(scheduler.consume(account, legacy))
            assertFalse(scheduler.consume(account, scheduledIntent().apply { removeExtra(GrabAlarmReceiver.EXTRA_TRIGGER_AT) }))
            assertTrue(scheduler.consume(account, scheduledIntent()))
            assertFalse(scheduler.consume(account, scheduledIntent()))
            assertFalse(prefs.contains("scheduled_id_$account"))
            prefs.edit().putBoolean("has_scheduled_task_$account", true).putLong("scheduled_trigger_$account", 123L).apply()
            assertFalse(scheduler.consume(account, scheduledIntent()))
            assertTrue(scheduler.consume(account, legacy))
            assertFalse(scheduler.consume(account, legacy))
        } finally {
            prefs.edit().remove("has_scheduled_task_$account").remove("scheduled_trigger_$account")
                .remove("scheduled_id_$account").remove("scheduled_tracking_$account").apply()
        }
    }
}
