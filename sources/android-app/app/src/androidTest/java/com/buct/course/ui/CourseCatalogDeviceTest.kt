package com.buct.course.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.buct.course.BuildConfig
import com.buct.course.academic.catalogGroupKey
import com.buct.course.demo.DemoData
import com.buct.course.manager.UserManager
import com.buct.course.ui.route.CourseListRoute
import com.buct.course.ui.screen.CourseCategoryTabs
import com.buct.course.ui.screen.CourseListScreen
import com.buct.course.ui.system.LocalPageDataState
import com.buct.course.ui.system.PageDataState
import com.buct.course.ui.theme.CourseSelectorTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** 演示包执行交互回归。测试不会选课、加入队列或调用学校接口。 */
class CourseCatalogDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun openDemo() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val user = UserManager.getInstance()
        user.init(compose.activity.applicationContext)
        user.startDemoSession(DemoData.school())
        user.sessionState.replace(DemoData.ACCOUNT_KEY)
        compose.setContent { CourseSelectorTheme { CourseListRoute() } }
        compose.waitUntil(8_000) { compose.onAllNodesWithText("主修课程").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun switchSearchRefreshAndReturnFromSelected() {
        openDemo()
        compose.onNodeWithText("主修课程").assertIsSelected()
        compose.onNodeWithText("数据结构与算法").assertIsDisplayed()
        compose.onNodeWithText("积极心理学").assertDoesNotExist()
        compose.onNodeWithText("素质教育课").performClick().assertIsSelected()
        compose.onNodeWithText("积极心理学").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("经济")
        compose.onNodeWithText("没有匹配的课程").assertIsDisplayed()
        compose.onNodeWithText("网络课程").performClick().assertIsSelected()
        compose.onNodeWithText("经济学思维").assertIsDisplayed()
        compose.onNodeWithText("电影音乐赏析").assertDoesNotExist()
        compose.onNodeWithContentDescription("取消搜索").performClick()
        compose.onNodeWithText("电影音乐赏析").performClick()
        compose.onNodeWithText("线上学习").assertIsDisplayed()
        compose.onNodeWithContentDescription("刷新").performClick()
        compose.onNodeWithText("网络课程").assertIsSelected()
        compose.onNodeWithText("线上学习").assertDoesNotExist()
        compose.onNodeWithText("已选").performClick()
        compose.onNodeWithText("网络课程").assertDoesNotExist()
        compose.onNodeWithText("可选").performClick()
        compose.onNodeWithText("网络课程").assertIsSelected()
        compose.onNodeWithText("电影音乐赏析").performClick()
        compose.onNodeWithText("线上学习").assertIsDisplayed()
    }

    @Test fun advancedFilterAndCategoryIntersect() {
        openDemo()
        compose.onNodeWithContentDescription("筛选").performClick()
        compose.onNodeWithText("通识选修").performClick()
        compose.onNodeWithText("应用").performClick()
        compose.onNodeWithText("没有匹配的课程").assertIsDisplayed()
        compose.onNodeWithText("素质教育课").performClick()
        compose.onNodeWithText("积极心理学").assertIsDisplayed()
        compose.onNodeWithText("网络课程").performClick()
        compose.onNodeWithText("经济学思维").assertIsDisplayed()
        compose.onNodeWithText("积极心理学").assertDoesNotExist()
    }

    @Test fun accountScopedTabSurvivesRenewalButNotAccountSwitch() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val user = UserManager.getInstance()
        user.init(compose.activity.applicationContext)
        user.startDemoSession(DemoData.school())
        user.sessionState.replace(DemoData.ACCOUNT_KEY)
        var pages by mutableStateOf(PageDataState())
        var mounted by mutableStateOf(true)
        compose.setContent {
            if (mounted) CompositionLocalProvider(LocalPageDataState provides pages) {
                CourseSelectorTheme { CourseListRoute() }
            }
        }
        compose.onNodeWithText("素质教育课").performClick().assertIsSelected()
        compose.runOnIdle { mounted = false }
        compose.runOnIdle { user.sessionState.replace(DemoData.ACCOUNT_KEY); mounted = true }
        compose.onNodeWithText("素质教育课").assertIsSelected()
        compose.onNodeWithText("积极心理学").assertIsDisplayed()
        compose.runOnIdle { mounted = false }
        compose.runOnIdle { pages = PageDataState(); user.sessionState.replace(DemoData.ACCOUNT_KEY); mounted = true }
        compose.onNodeWithText("主修课程").assertIsSelected()
    }

    @Test fun switchingCategoryClearsBatchChecksWithoutSubmitting() {
        openDemo()
        compose.onNodeWithText("网络课程").performClick()
        compose.onNodeWithText("电影音乐赏析").performClick()
        compose.onNodeWithText("线上学习").performTouchInput { longClick() }
        compose.onNodeWithText("已选 1 门课程").assertExists()
        compose.onNodeWithText("主修课程").performClick()
        compose.onNodeWithText("已选 1 门课程").assertDoesNotExist()
        compose.onNodeWithText("批量抢课 (1)").assertDoesNotExist()
    }

    @Test fun liveRowsOpenWhileOtherPagesAreLoadingButCachedRowsDoNot() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val rows = DemoData.availableCourses()
        val cached = rows.take(2)
        var ready by mutableStateOf(false)
        var more by mutableStateOf(false)
        var requests = 0
        compose.setContent {
            CourseSelectorTheme {
                CourseListScreen(
                    courses = if (more) rows.take(4) else cached, isLoading = true,
                    onRefresh = {}, onSearch = {}, onCourseSelect = {}, onAutoGrab = {},
                    isDetailsReady = ready, detailsGeneration = 1,
                    onFetchDetails = { _, done -> requests++; done(true) }
                )
            }
        }
        compose.onNodeWithContentDescription("展开教学班").assertIsNotEnabled()
        compose.runOnIdle { ready = true }
        compose.onNodeWithText("数据结构与算法").performTouchInput { click(center) }
        compose.onNodeWithText("博学楼 A203").assertIsDisplayed()
        compose.runOnIdle { more = true }
        compose.onNodeWithText("博学楼 A203").assertIsDisplayed()
        compose.onNodeWithText("人工智能导论").assertExists()
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test fun detailFailureStaysOnTheCourseUntilRetrySucceeds() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val courses = DemoData.availableCourses().take(2)
        val errors = mutableStateMapOf<String, String>()
        var requests = 0
        val message = "教学班详情查询失败，请点课程重试"
        compose.setContent {
            CourseSelectorTheme {
                CourseListScreen(
                    courses = courses, isLoading = false,
                    onRefresh = {}, onSearch = {}, onCourseSelect = {}, onAutoGrab = {},
                    isDetailsReady = true, detailsGeneration = 1, detailErrors = errors,
                    onFetchDetails = { rows, done ->
                        val key = rows.first().catalogGroupKey()
                        if (++requests == 1) errors[key] = message else errors.remove(key)
                        done(requests > 1)
                    }
                )
            }
        }
        compose.onNodeWithContentDescription("展开教学班").performClick()
        compose.onNodeWithText("博学楼 A203").assertDoesNotExist()
        compose.onNodeWithText(message).assertIsDisplayed().performClick()
        compose.onNodeWithText(message).assertDoesNotExist()
        compose.onNodeWithText("博学楼 A203").assertIsDisplayed()
        compose.runOnIdle { assertEquals(2, requests) }
    }

    @Test fun narrowScreenKeepsEverySchoolTabReachable() {
        assumeTrue(BuildConfig.UI_PREVIEW)
        val titles = listOf("主修课程", "素质教育课", "网络课程", "其他课程")
        compose.setContent {
            var selected by remember { mutableStateOf(titles.last()) }
            CourseSelectorTheme {
                Box(Modifier.width(240.dp)) { CourseCategoryTabs(titles, selected) { selected = it } }
            }
        }
        compose.onNodeWithText(titles.last()).assertIsSelected().assertIsDisplayed()
        compose.onNodeWithText(titles.first()).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText(titles.last()).performScrollTo().assertIsDisplayed().performClick().assertIsSelected()
    }
}
