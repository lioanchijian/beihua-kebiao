package com.buct.course.ui.route

import com.buct.course.ui.theme.moduleEntrance

import com.buct.course.ui.system.GlassToaster
import com.buct.course.ui.system.SystemDialog
import com.buct.course.ui.system.SystemPrimaryButton
import com.buct.course.ui.system.SystemSecondaryButton
import com.buct.course.ui.system.reportNoticeAnchor
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.buct.course.demo.DemoData
import com.buct.course.academic.catalogGroupKey
import com.buct.course.academic.catalogSelectionKey
import com.buct.course.manager.CourseCacheManager
import com.buct.course.manager.SmartSelector
import com.buct.course.manager.TrackedCourse
import com.buct.course.manager.isFullClass
import com.buct.course.academic.AcademicGrabRuntimeStore
import com.buct.course.academic.AcademicGrabScheduler
import com.buct.course.manager.UserManager
import com.buct.course.model.Course
import com.buct.course.model.SchoolConfig
import com.buct.course.network.CourseApiClient
import com.buct.course.ui.screen.CourseListScreen
import com.buct.course.ui.screen.toDynamicDisplayTags
import com.buct.course.ui.route.SelectedCoursesRoute
import com.buct.course.utils.CourseParser
import com.buct.course.utils.CourseNameKit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.buct.course.manager.SessionToken
import com.buct.course.model.CourseFilter
import com.buct.course.network.BuctCourseCatalog
import com.buct.course.network.BuctCourseQueries
import com.buct.course.network.CourseTabParam
import com.buct.course.network.SessionExpiredException
import com.buct.course.network.selectionWindow
import com.buct.course.network.viewOnlyReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import android.content.Context
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Color.Companion.White
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.sp
import com.buct.course.ui.theme.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy

/**
 * 分段栏按压时轨道会整块外扩约 8.7dp（`LiquidSegmentedControl` 的 layerBlock：
 * 16dp 宽度增益 + 滑块 1.035 的联动），而 `CenterAlignedTopAppBar` 的居中逻辑会把
 * 标题左移到刚好贴住 actions——静止态两者边缘相接，按压那一下就压到搜索芯片上。
 * 这里留出的余量比外扩略大一点。
 */
private val SegmentedPressSlack = 10.dp

private fun catalogMessage(error: Exception, fallback: String): String = when (error) {
    is BuctCourseCatalog.DetailError -> error.message ?: fallback
    is SessionExpiredException -> "登录状态已过期，请更新登录状态后刷新"
    is TimeoutCancellationException -> "教务查询超时，请重试"
    else -> fallback
}

private const val CourseRouteSnapshotMaxAgeMs = 5 * 60 * 1000L

/** 只缓存页面数据和交互状态，不保留任何页面 Composition 或 Backdrop 图层。 */
private data class CourseListRouteSnapshot(
    val savedAtMs: Long,
    val courses: List<Course>,
    val allCourses: List<Course>,
    val showSelectedCourses: Boolean,
    val isSearchActive: Boolean,
    val searchQuery: String,
    val isMultiSelectMode: Boolean,
    val selectedClassIds: Set<String>,
    val courseParams: Map<String, String>?,
    val session: SessionToken,
    val courseTabs: List<CourseTabParam>,
    val activeFilter: com.buct.course.model.CourseFilter?,
    val draftFilter: com.buct.course.model.CourseFilter,
    val filterOptionsMessage: String,
    val filterCategories: List<CourseParser.FilterCategory>
)

private object CourseListRouteMemoryCache {
    private val snapshots = mutableMapOf<String, CourseListRouteSnapshot>()

    fun get(accountKey: String): CourseListRouteSnapshot? = snapshots[accountKey]?.takeIf {
        System.currentTimeMillis() - it.savedAtMs <= CourseRouteSnapshotMaxAgeMs
    }

    fun put(accountKey: String, snapshot: CourseListRouteSnapshot) {
        snapshots[accountKey] = snapshot
    }
}

private data class RuntimeFilterSource(
    val switchName: String,
    val name: String,
    val paramName: String,
    val url: String,
    val keyField: String,
    val labelField: String
)

private fun runtimeFilterSources(indexParams: Map<String, String>): List<RuntimeFilterSource> {
    val locale = indexParams["localeKey"]?.takeIf { it.isNotBlank() } ?: "zh_CN"
    val njdmForModel = if (indexParams["zzxkgjcxkg_tjbj"] == "1") {
        indexParams["njdm_id"]?.takeIf { it.isNotBlank() } ?: "w"
    } else {
        "w"
    }

    return listOf(
        RuntimeFilterSource("zzxkgjcxkg_kkxy", "开课学院", "kkbm_id_list", "/jwglxt/xkgl/common_queryKkbmPaged.html?localeKey=$locale", "jg_id", "jgmc"),
        RuntimeFilterSource("zzxkgjcxkg_nj", "年级", "njdm_id_list", "/jwglxt/xkgl/common_queryNjPaged.html?njdm_id=$njdmForModel", "njdm_id", "njmc"),
        RuntimeFilterSource("zzxkgjcxkg_xy", "学院", "jg_id_list", "/jwglxt/xkgl/common_queryXyPaged.html?localeKey=$locale&jg_id=w", "jg_id", "jgmc"),
        RuntimeFilterSource("zzxkgjcxkg_zy", "专业", "zyh_id_list", "/jwglxt/xkgl/common_queryZyPaged.html?localeKey=$locale&zyh_id=w", "zyh_id", "zymc"),
        RuntimeFilterSource("zzxkgjcxkg_kclb", "课程类别", "kclb_id_list", "/jwglxt/xkgl/common_queryKclbListPaged.html", "kclbdm", "kclbmc"),
        RuntimeFilterSource("zzxkgjcxkg_kcxz", "课程性质", "kcxzdm_list", "/jwglxt/xkgl/common_queryKcxzPaged.html", "dm", "mc"),
        RuntimeFilterSource("zzxkgjcxkg_kcgs", "课程归属", "kcgs_list", "/jwglxt/xkgl/common_queryKcgsPaged.html", "kcgsdm", "kcgsmc"),
        RuntimeFilterSource("zzxkgjcxkg_jxms", "教学模式", "jxms_list", "/jwglxt/xtgl/comm_cxJcsjList.html?lxdm=0032", "dm", "mc"),
        RuntimeFilterSource("zzxkgjcxkg_skxq", "上课星期", "sksj_list", "/jwglxt/xtgl/comm_cxJcsjList.html?lxdm=0036", "dm", "mc"),
        RuntimeFilterSource("zzxkgjcxkg_skjc", "上课节次", "skjc_list", "/jwglxt/xkgl/common_querySkjcList.html", "dm", "dm")
    )
}

private fun loadFilterCategoriesFromRuntimeSource(
    school: SchoolConfig,
    indexHtml: String,
    indexParams: Map<String, String>,
    parsedFromHtml: List<CourseParser.FilterCategory> = CourseParser.parseFilterOptions(indexHtml)
): List<CourseParser.FilterCategory> {
    if (parsedFromHtml.isNotEmpty()) return parsedFromHtml

    val categories = mutableListOf<CourseParser.FilterCategory>()
    val api = CourseApiClient.getInstance()

    runtimeFilterSources(indexParams).forEach { source ->
        if (indexParams[source.switchName] != "1") return@forEach
        val json = api.fetchCourseFilterDataSync(school, source.url)
        if (json.isNullOrBlank() || json.trimStart().startsWith("<")) {
            android.util.Log.w("CourseListRoute", "筛选项接口无有效 JSON: ${source.paramName}")
            return@forEach
        }

        val options = CourseParser.parseFilterOptionsFromJson(json, source.keyField, source.labelField)
        if (options.isNotEmpty()) {
            categories.add(CourseParser.FilterCategory(source.name, source.paramName, options))
        }
    }

    if (indexParams["zzxkgjcxkg_sfcx"] == "1") {
        categories.add(
            CourseParser.FilterCategory(
                "是否重修",
                "cxbj_list",
                listOf(
                    CourseParser.FilterOption("1", "是"),
                    CourseParser.FilterOption("0", "否")
                )
            )
        )
    }
    if (indexParams["zzxkgjcxkg_ywyl"] == "1") {
        categories.add(
            CourseParser.FilterCategory(
                "有无余量",
                "yl_list",
                listOf(
                    CourseParser.FilterOption("1", "有"),
                    CourseParser.FilterOption("0", "无")
                )
            )
        )
    }

    android.util.Log.d("CourseListRoute", "动态筛选条件加载完成: ${categories.size} 类")
    return categories
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseListRoute(onOpenWorkbench: (() -> Unit)? = null) {
    val academicSchool = UserManager.getInstance().currentSchool
    if (!UserManager.getInstance().isDemoMode && academicSchool != null && com.buct.course.academic.AcademicGatewayFactory.supports(academicSchool)) {
        AcademicCourseListRoute(academicSchool)
        return
    }
    val session by UserManager.getInstance().sessionState.state.collectAsState()
    // 续期会重建整个工具箱子页面。账号级页面状态只保留分类名，不能保留旧轮次参数。
    val category = com.buct.course.ui.system.rememberPageData<String?>("buct.courses.category") { null }
    key(session.token) { BuctCourseListRoute(session.token, category, onOpenWorkbench) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BuctCourseListRoute(boundSession: SessionToken, category: MutableState<String?>, onOpenWorkbench: (() -> Unit)?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDemoMode = remember { UserManager.getInstance().isDemoMode }
    val routeAccountKey = boundSession.accountStorageKey
    var tracked by remember {
        mutableStateOf(if (isDemoMode) DemoData.trackedCourse else TrackedCourse.current())
    }
    var replacing by remember { mutableStateOf<TrackedCourse?>(null) }
    val grabPrefs = remember { context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE) }

    val scheduler = remember { AcademicGrabScheduler(context) }
    fun taskLocked() = !isDemoMode && (AcademicGrabRuntimeStore.get(routeAccountKey).running ||
        scheduler.isScheduled(routeAccountKey))

    fun showTracking() {
        if (!isDemoMode && !taskLocked() && UserManager.getInstance().sessionState.isCurrent(boundSession)) {
            grabPrefs.edit().putBoolean("fuzzy_match_mode_$routeAccountKey", true).apply()
        }
        onOpenWorkbench?.invoke()
    }

    fun canEditTask(): Boolean {
        if (!UserManager.getInstance().sessionState.isCurrent(boundSession)) return false
        if (taskLocked()) {
            GlassToaster.show("请先到工作台停止执行或取消定时任务")
            return false
        }
        return true
    }

    fun saveTracking(target: TrackedCourse) {
        if (!canEditTask()) return
        if (isDemoMode) {
            DemoData.trackedCourse = target
        } else {
            SmartSelector.getInstance().setFuzzyMatchTarget(target.id, target.name, target.round, target.category)
            grabPrefs.edit().putBoolean("fuzzy_match_mode_$routeAccountKey", true).apply()
        }
        tracked = target
        GlassToaster.show("已跟踪整门课，可在工作台启动监控")
    }

    fun track(target: TrackedCourse) {
        if (target.id.isBlank()) {
            GlassToaster.show("课程编号缺失，请刷新课程列表")
            return
        }
        if (tracked?.let { it.id == target.id && it.round == target.round && it.category == target.category } == true) {
            showTracking()
            return
        }
        if (!canEditTask()) return
        if (tracked != null) replacing = target else saveTracking(target)
    }

    replacing?.let { next ->
        SystemDialog(
            onDismissRequest = { replacing = null },
            title = { Text("更换跟踪课程？", style = MaterialTheme.typography.titleLarge) },
            confirmButton = {
                SystemPrimaryButton(text = "更换", onClick = { replacing = null; saveTracking(next) },
                    modifier = Modifier.fillMaxWidth())
            },
            dismissButton = {
                SystemSecondaryButton(text = "取消", onClick = { replacing = null }, modifier = Modifier.fillMaxWidth())
            }
        ) {
            Text("当前跟踪「${tracked?.name}」。更换后将跟踪「${next.name}」的所有教学班，已添加的教学班队列会保留。")
        }
    }

    val requests = remember { com.buct.course.manager.SessionRequestGate(UserManager.getInstance().sessionState) }
    DisposableEffect(requests) { onDispose { requests.cancelAll() } }
    val restoredSnapshot = remember(routeAccountKey) {
        CourseListRouteMemoryCache.get(routeAccountKey)?.takeIf { it.session == boundSession }
    }
    var catalogJob by remember { mutableStateOf<Job?>(null) }
    var detailRevision by remember { mutableIntStateOf(0) }
    val detailErrors = remember { mutableStateMapOf<String, String>() }
    var hasFreshCatalog by remember { mutableStateOf(restoredSnapshot != null) }
    var failedCategories by remember { mutableStateOf(emptySet<String>()) }
    var catalogError by remember { mutableStateOf<String?>(null) }

    // Data State
    var courses by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.courses ?: emptyList(), referentialEqualityPolicy())
    }
    var allCourses by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.allCourses ?: emptyList(), referentialEqualityPolicy())
    }
    var isLoading by remember { mutableStateOf(false) }
    var selectedRevision by remember(boundSession) { mutableIntStateOf(0) }
    var selectedLoading by remember(boundSession) { mutableStateOf(false) }
    var isBatchSelecting by remember { mutableStateOf(false) }
    
    // UI State
    var showSelectedCourses by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.showSelectedCourses ?: false)
    }
    var isSearchActive by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.isSearchActive ?: false)
    }
    var searchQuery by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.searchQuery.orEmpty())
    }
    var selectedCourseForDetails by remember(routeAccountKey) {
        mutableStateOf<Course?>(null)
    }
    
    // Multi-Select State
    var isMultiSelectMode by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.isMultiSelectMode ?: false)
    }
    var selectedClassIds by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.selectedClassIds ?: emptySet())
    }
    
    // Logic State
    var courseParams by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.courseParams)
    }
    var courseTabs by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.courseTabs ?: emptyList())
    }
    val categoryNames = if (courseTabs.isNotEmpty()) {
        courseTabs.map { it.title }.distinct()
    } else {
        // 老缓存没有分类名，仍可显示占位列表，不能误按课程性质拆分。
        allCourses.map { it.catalogTabName.orEmpty() }.distinct()
    }.takeIf { names -> names.none { it.isBlank() } }.orEmpty()
    val activeCategory = category.value?.takeIf { it in categoryNames } ?: categoryNames.firstOrNull()
    
    // Filter State
    var showFilterPanel by remember { mutableStateOf(false) }
    var filterAnchor by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var activeFilter by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.activeFilter)
    }
    var draftFilter by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.draftFilter ?: com.buct.course.model.CourseFilter())
    }
    var isFilterLoading by remember { mutableStateOf(false) }
    var isFilterOptionsLoading by remember { mutableStateOf(false) }
    var filterOptionsMessage by remember(routeAccountKey) {
        mutableStateOf(
            restoredSnapshot?.filterOptionsMessage
                ?: "筛选条件加载失败，请下拉刷新重试"
        )
    }
    var filterCategories by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.filterCategories ?: emptyList())
    }

    val snapshotForCache = CourseListRouteSnapshot(
        savedAtMs = System.currentTimeMillis(),
        courses = courses,
        allCourses = allCourses,
        showSelectedCourses = showSelectedCourses,
        isSearchActive = isSearchActive,
        searchQuery = searchQuery,
        isMultiSelectMode = isMultiSelectMode,
        selectedClassIds = selectedClassIds,
        courseParams = courseParams,
        session = boundSession,
        courseTabs = courseTabs,
        activeFilter = activeFilter,
        draftFilter = draftFilter,
        filterOptionsMessage = filterOptionsMessage,
        filterCategories = filterCategories
    )
    val latestSnapshotForCache by rememberUpdatedState(snapshotForCache)
    val canCacheSnapshot by rememberUpdatedState(
        hasFreshCatalog && failedCategories.isEmpty() && catalogError == null &&
            !isLoading && !isFilterLoading && !isFilterOptionsLoading
    )
    DisposableEffect(routeAccountKey) {
        onDispose {
            if (canCacheSnapshot) {
                CourseListRouteMemoryCache.put(routeAccountKey, latestSnapshotForCache)
            }
        }
    }
    
    com.buct.course.ui.system.ReportPageContent(courses.isNotEmpty())
    val isDetailsReady = isDemoMode || hasFreshCatalog

    // Helpers
    fun exitMultiSelectMode() {
        isMultiSelectMode = false
        selectedClassIds = emptySet()
    }
    
    fun isCurrentAccount(accountKey: String): Boolean =
        UserManager.getInstance().sessionState.isCurrent(boundSession) &&
            boundSession.accountStorageKey == accountKey

    fun resetDetails() {
        detailRevision++
        detailErrors.clear()
        selectedCourseForDetails = null
        exitMultiSelectMode()
    }

    fun loadCoursesInternal(forceRefresh: Boolean, filter: CourseFilter? = null) {
        val ticket = requests.begin("courses")
        if (ticket.session != boundSession) return
        catalogJob?.cancel()
        resetDetails()
        failedCategories = emptySet()
        catalogError = null
        activeFilter = filter
        isLoading = false
        isFilterLoading = false
        if (isDemoMode) {
            if (allCourses.isEmpty() || forceRefresh) allCourses = DemoData.availableCourses()
            courses = if (filter == null) allCourses else DemoData.filterCourses(allCourses, filter)
            courseParams = mapOf("bklx_id" to "demo", "xkxnm" to "2025", "xkxqm" to "12")
            filterCategories = DemoData.filterCategories()
            hasFreshCatalog = true
            isFilterOptionsLoading = false
            filterOptionsMessage = ""
            if (forceRefresh) GlassToaster.show("演示课程已重置")
            return
        }
        val school = UserManager.getInstance().currentSchool ?: return
        val query = BuctCourseQueries(school, boundSession)
        val filtering = filter != null
        val accountKey = boundSession.accountStorageKey
        hasFreshCatalog = false
        if (!filtering) {
            // 本地缓存只用于占位。当前会话的分类、轮次和详情参数必须从教务重新取得。
            courseParams = null
            courseTabs = emptyList()
            isLoading = true
            isFilterOptionsLoading = true
            filterOptionsMessage = "正在加载筛选条件…"
            if (forceRefresh) GlassToaster.show("正在刷新课程列表…")
        } else {
            isFilterLoading = true
        }
        catalogJob = scope.launch {
            try {
                if (!filtering) {
                    if (!forceRefresh && allCourses.isEmpty()) {
                        val cached = withContext(Dispatchers.IO) {
                            CourseCacheManager.getCachedCourses(context, accountKey).orEmpty()
                        }
                        if (!requests.isCurrent(ticket)) return@launch
                        allCourses = cached
                        courses = cached
                    }
                    // 自动进入时工具箱已经续期。手动刷新也走同一个入口和冷却策略。
                    if (forceRefresh) com.buct.course.utils.SessionRepair.onPageEntry(context, boundSession)
                    if (!requests.isCurrent(ticket)) return@launch
                    val html = query.index()
                    val (index, tabs) = withContext(Dispatchers.Default) {
                        val params = CourseParser.parseCourseParams(html)
                        params to BuctCourseCatalog.tabs(html, params)
                    }
                    if (!requests.isCurrent(ticket)) return@launch
                    if (tabs.isEmpty()) throw BuctCourseCatalog.DetailError("教务暂未开放选课查询，请稍后刷新")
                    courseParams = index
                    courseTabs = tabs
                    category.value = category.value?.takeIf { name -> tabs.any { it.title == name } }
                        ?: tabs.first().title.takeIf { it.isNotBlank() }
                    launch {
                        val categories = withContext(Dispatchers.IO) {
                            CourseApiClient.getInstance().runWithSession(boundSession) {
                                loadFilterCategoriesFromRuntimeSource(school, html, index)
                            }
                        }
                        if (requests.isCurrent(ticket)) {
                            filterCategories = categories
                            isFilterOptionsLoading = false
                            filterOptionsMessage = if (categories.isEmpty()) "筛选条件加载失败，请下拉刷新重试" else ""
                        }
                    }
                }
                val index = courseParams ?: throw BuctCourseCatalog.DetailError("请先刷新课程列表")
                var received = false
                val order = courseTabs.sortedByDescending { it.title == category.value }
                val failed = query.courses(index, order, filter) { page ->
                    withContext(Dispatchers.Main) {
                        if (requests.isCurrent(ticket)) {
                            // 首个新页替换旧缓存；后续分页只追加，保留并发返回的详情。
                            courses = if (received) courses + page else page
                            received = true
                            hasFreshCatalog = true
                            if (!filtering) allCourses = courses
                        }
                    }
                }
                if (!requests.isCurrent(ticket)) return@launch
                failedCategories = failed
                if (failed.isNotEmpty() && !received) {
                    throw BuctCourseCatalog.DetailError("课程查询未完成，请刷新重试")
                }
                if (!received) courses = emptyList()
                hasFreshCatalog = true
                if (!filtering) {
                    allCourses = courses
                    val complete = allCourses
                    if (failed.isEmpty()) withContext(Dispatchers.IO) {
                        if (requests.isCurrent(ticket)) CourseCacheManager.saveCourses(context, complete, accountKey)
                    }
                }
                if (!requests.isCurrent(ticket)) return@launch
                when {
                    failed.isNotEmpty() -> GlassToaster.show("部分分类加载失败，请刷新重试")
                    filtering -> GlassToaster.show("筛选完成，各分类共 ${courses.size} 个教学班")
                    forceRefresh -> GlassToaster.show("刷新完成，各分类共 ${courses.size} 个教学班")
                }
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (!requests.isCurrent(ticket)) return@launch
                if (filtering) {
                    resetDetails()
                    activeFilter = null
                    courses = allCourses
                    hasFreshCatalog = courseParams != null && e !is SessionExpiredException
                } else if (isFilterOptionsLoading) {
                    isFilterOptionsLoading = false
                    filterOptionsMessage = "筛选条件加载失败，请下拉刷新重试"
                }
                if (e is SessionExpiredException) {
                    hasFreshCatalog = false
                    resetDetails()
                }
                val message = catalogMessage(e, "课程列表查询失败，请下拉刷新重试")
                catalogError = message
                GlassToaster.show(message)
            } finally {
                if (requests.isCurrent(ticket)) {
                    isLoading = false
                    isFilterLoading = false
                }
            }
        }
    }

    val loadCourses = {
        showFilterPanel = false
        loadCoursesInternal(forceRefresh = true)
    }
    val onFilterClear: () -> Unit = {
        if (isFilterLoading) {
            requests.cancel("courses")
            catalogJob?.cancel()
            isFilterLoading = false
        }
        resetDetails()
        activeFilter = null
        if (courseParams != null && !isFilterLoading && !isLoading && catalogError == null) {
            hasFreshCatalog = true
        }
        draftFilter = CourseFilter()
        courses = allCourses
    }
    val onFilterApply: (CourseFilter) -> Unit = { filter ->
        showFilterPanel = false
        when {
            filter.isEmpty() -> onFilterClear()
            isLoading || isFilterOptionsLoading -> GlassToaster.show("课程列表正在加载，请稍后再试")
            !hasFreshCatalog -> GlassToaster.show("请先刷新课程列表")
            else -> loadCoursesInternal(forceRefresh = false, filter = filter)
        }
    }

    LaunchedEffect(boundSession) {
        if (restoredSnapshot == null) loadCoursesInternal(forceRefresh = false)
    }

    val busy = if (showSelectedCourses) selectedLoading else isLoading || isFilterLoading
    val visibleCourses = BuctCourseCatalog.visibleCourses(courses, activeCategory, searchQuery)

    fun fetchDetailsForClasses(classes: List<Course>, onComplete: (Boolean) -> Unit) {
        if (isDemoMode) return onComplete(classes.isNotEmpty())
        val school = UserManager.getInstance().currentSchool
        val first = classes.firstOrNull() ?: return onComplete(false)
        val group = first.catalogGroupKey()
        val index = courseParams
        val tab = courseTabs.firstOrNull { it.matches(first) }
        if (school == null || tab == null || index == null || !hasFreshCatalog) {
            detailErrors[group] = "课程分类已变更，请下拉刷新再试"
            return onComplete(false)
        }
        val revision = detailRevision
        detailErrors.remove(group)
        val allClasses = courses.filter { it.catalogGroupKey() == group }
        scope.launch {
            var success = false
            try {
                val updated = BuctCourseQueries(school, boundSession).details(index, tab, allClasses)
                if (revision != detailRevision || !isCurrentAccount(routeAccountKey)) return@launch
                // Course.equals 不比较教室、容量等字段。按教学班唯一标识更新列表后再展开。
                val byId = updated.associateBy { it.getUuid() }
                fun merge(rows: List<Course>) = rows.map { byId[it.getUuid()] ?: it }
                courses = merge(courses)
                if (activeFilter == null) allCourses = courses
                success = true
            } catch (e: Exception) {
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                if (revision == detailRevision && isCurrentAccount(routeAccountKey)) {
                    detailErrors[group] = catalogMessage(e, "教学班详情查询失败，请点课程重试")
                }
            } finally {
                onComplete(success)
            }
        }
    }

    // Selection Logic
    val performSelection = remember {
        fun(course: Course) {
            if (isDemoMode) {
                course.isSelected = true
                courses = courses.toList()
                allCourses = allCourses.toList()
                GlassToaster.show("演示抢课成功：${course.name}")
                return
            }
            val userManager = UserManager.getInstance()
            val school = userManager.currentSchool ?: return
            val requestAccountKey = userManager.currentAccountStorageKey
            val paramsSnapshot = courseParams?.toMap()
            GlassToaster.show("正在选课：${course.name}…")
            
            // 使用协程异步执行选课，完成后显示结果
            scope.launch(Dispatchers.IO) {
                if (!isCurrentAccount(requestAccountKey)) return@launch
                val logic = CourseSelectionLogic(context, school, paramsSnapshot, requestAccountKey)
                val result = logic.performSelectionSync(course)
                
                withContext(Dispatchers.Main) {
                    if (!isCurrentAccount(requestAccountKey)) return@withContext
                    if (result) {
                        GlassToaster.show("选课成功：${course.name}")
                        course.isSelected = true
                        // 🔧 强制刷新 UI 并保存到持久化缓存
                        courses = courses.toList()
                        allCourses = allCourses.toList()
                        CourseCacheManager.saveCourses(context, allCourses, requestAccountKey)
                    } else {
                        // 失败消息已经在 performSelectionSync 中显示
                    }
                }
            }
        }
    }
    
    // Batch Selection Logic
    val performBatchSelection = remember {
        fun(selectedCourses: List<Course>) {
            if (isDemoMode) {
                selectedCourses.forEach { it.isSelected = true }
                courses = courses.toList()
                allCourses = allCourses.toList()
                GlassToaster.show("演示批量抢课完成：成功 ${selectedCourses.size} 门")
                return
            }
            val userManager = UserManager.getInstance()
            val school = userManager.currentSchool ?: return
            val requestAccountKey = userManager.currentAccountStorageKey
            val paramsSnapshot = courseParams?.toMap()
            isBatchSelecting = true
            GlassToaster.show("开始批量抢课，共 ${selectedCourses.size} 门课程")
            
            scope.launch(Dispatchers.IO) {
                if (!isCurrentAccount(requestAccountKey)) return@launch
                val logic = CourseSelectionLogic(context, school, paramsSnapshot, requestAccountKey)
                var successCount = 0
                var failCount = 0
                
                selectedCourses.forEachIndexed { index, course ->
                    if (!isCurrentAccount(requestAccountKey)) return@launch
                    withContext(Dispatchers.Main) {
                        if (!isCurrentAccount(requestAccountKey)) return@withContext
                        GlassToaster.show("正在抢课 (${index + 1}/${selectedCourses.size}): ${course.name}")
                    }
                    
                    val result = logic.performSelectionSync(course)
                    if (!isCurrentAccount(requestAccountKey)) return@launch
                    if (result) successCount++ else failCount++
                    
                    Thread.sleep(500)
                }
                
                withContext(Dispatchers.Main) {
                    if (!isCurrentAccount(requestAccountKey)) return@withContext
                    isBatchSelecting = false
                    GlassToaster.show("批量抢课完成！成功：$successCount 门，失败：$failCount 门")
                }
            }
        }
    }

    // 🔧 视图切换容器（带平滑动画）
    val topBarBackdrop = com.buct.course.ui.system.LocalAppBackdrop.current
    val topBarUseGlass = topBarBackdrop != null && com.buct.course.ui.system.isBackdropSupported()
    // 顶栏筛选钮的角标数量。与已激活标签栏读同一个来源，两处永远一致。
    val activeFilterCount = remember(activeFilter, filterCategories) {
        activeFilter?.toDynamicDisplayTags(filterCategories)?.size ?: 0
    }
    // 顶栏几何按屏幕余量收：宽屏与 20:9 上算出来就是原来的 64dp / 52dp / 200dp。
    val screen = com.buct.course.ui.system.rememberScreenMetrics()
    val topBarHeight = com.buct.course.ui.system.TopBarLayoutMetrics.height()
    val topBarSegmentHeight = com.buct.course.ui.system.TopBarLayoutMetrics.segmentHeight()
    // 右侧芯片组占掉约 118dp（三枚 34dp 芯片 + 两道 4dp 间距 + 8dp 右边距），
    // M3 的居中逻辑只能把标题往左推：360dp 宽的屏幕上 200dp 的分段栏会被挤到
    // 只剩 26dp 左边距。窄屏收窄它，左右留白才回到一个能读的比例
    //（真正的居中要求控件 ≤ 108dp，那就太小了）。
    val topBarSegmentWidth = com.buct.course.ui.system.TopBarLayoutMetrics.segmentWidth()
    val topBarTint = if (com.buct.course.ui.system.rememberGlassDarkTheme()) MaterialTheme.colorScheme.surface.copy(alpha = 0.9f) else White.copy(alpha = 0.60f)
    com.buct.course.ui.theme.ReportStatusBarSurface(topBarTint)
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            // 三态顶栏：玻璃外壳（不支持时回退实色）
            val topBarShellModifier = if (topBarUseGlass && topBarBackdrop != null) {
                Modifier
                    .fillMaxWidth()
                    // 下缘【齐边】收尾，不做渐隐：把渐隐抹在模糊结果上只是把"模糊的那一份"
                    // 按 alpha 混到清晰的原图上，两份图像叠在一起就是一条肉眼可见的重影带
                    // （iOS 的 scroll edge effect 渐变的是模糊半径，一次 drawBackdrop 做不到）。
                    // 这是一条"条"的边界，本来就该有边——那圈默认的边缘高光已经关掉了。
                    .drawBackdrop(
                        backdrop = topBarBackdrop,
                        shape = { RoundedCornerShape(0.dp) },
                        effects = {
                            vibrancy()
                            blur(6.dp.toPx())
                        },
                        // 库的默认值不是 null：全宽直角矩形的那圈边缘高光在屏幕上只剩
                        // "页眉底部一道亮线"，就是它。投影同理（Offscreen 遮罩也会裁掉它）。
                        highlight = { null },
                        shadow = { null },
                        innerShadow = { null },
                        onDrawSurface = { drawRect(topBarTint) }
                    )
            } else {
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
            }
            Column(modifier = Modifier.moduleEntrance(0).reportNoticeAnchor()) {
            Box(modifier = topBarShellModifier) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AnimatedContent(
                    targetState = when {
                        isSearchActive -> "search"
                        isMultiSelectMode -> "multiSelect"
                        else -> "standard"
                    },
                    transitionSpec = {
                        if (targetState == "search" || initialState == "search") {
                            (fadeIn() + expandVertically(expandFrom = Alignment.Top)).togetherWith(
                                fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
                            )
                        } else {
                            fadeIn().togetherWith(fadeOut())
                        }
                    },
                    label = "TopBarMode"
                ) { mode ->
                    when (mode) {
                        "search" -> {
                            // 🔍 沉浸式搜索顶栏
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .height(topBarHeight)
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { 
                                    isSearchActive = false
                                    searchQuery = ""
                                }) { 
                                    Icon(Icons.Default.Close, contentDescription = "取消搜索", tint = MaterialTheme.colorScheme.onSurface)
                                }
                                com.buct.course.ui.system.GlassTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = "搜本类课程名、教师或编号",
                                    leadingIcon = Icons.Default.Search,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                        }
                        "multiSelect" -> {
                            //  Sélection 模式顶栏
                            TopAppBar(
                                title = { Text("已选 ${selectedClassIds.size} 门课程", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface) },
                                navigationIcon = {
                                    IconButton(onClick = { exitMultiSelectMode() }) {
                                        Icon(Icons.Default.Close, contentDescription = "取消", tint = MaterialTheme.colorScheme.onSurface)
                                    }
                                },
                                actions = {
                                    TextButton(onClick = {
                                        val selectable = visibleCourses.filter { !it.isSelected && it.viewOnlyReason() == null }
                                        if (selectedClassIds.size == selectable.size) {
                                            selectedClassIds = emptySet()
                                        } else {
                                            selectedClassIds = selectable.map { it.catalogSelectionKey() }.toSet()
                                        }
                                    }) {
                                        Text("全选", color = NeuPrimary, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = Color.Transparent,
                                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface
                                )
                            )
                        }
                        else -> {
                            // 🏠 标准模式：液态玻璃分段选择器
                            CenterAlignedTopAppBar(
                                expandedHeight = topBarHeight,
                                title = {
                                    // 宽度先扣掉右侧芯片组的硬占用，只在右侧留出按压外扩的余量
                                    Box(modifier = Modifier.padding(end = SegmentedPressSlack)) {
                                        com.buct.course.ui.system.SystemSegmentedControl(
                                            options = listOf("可选", "已选"),
                                            selectedIndex = if (showSelectedCourses) 1 else 0,
                                            onSelect = { index -> showSelectedCourses = index == 1 },
                                            modifier = Modifier.width(topBarSegmentWidth),
                                            height = topBarSegmentHeight
                                        )
                                    }
                                },
                                actions = {
                                    // 与课表/成绩顶栏同一套液体玻璃芯片组（静止独立、按压折射
                                    // 并向最近邻居融合）。原先是两枚 Material IconButton，
                                    // 在这套顶栏里是上一个版本遗留的控件。
                                    //
                                    // 搜索与筛选只在"可选"页出现。一条主进度 + 两段子区间，
                                    // 于是两枚芯片错相收拢：收起时筛选先被刷新芯片吸走、
                                    // 搜索随后，回来时反过来——同时消失只读得出"没了"，
                                    // 错开才读得出"被依次吸收"。
                                    val chipsPresence by animateFloatAsState(
                                        targetValue = if (showSelectedCourses) 0f else 1f,
                                        animationSpec = MotionSpring.liquidSettle(),
                                        label = "courseTopBarChips"
                                    )
                                    val searchPresence =
                                        (chipsPresence / 0.72f).coerceIn(0f, 1f)
                                    val filterPresence =
                                        ((chipsPresence - 0.28f) / 0.72f).coerceIn(0f, 1f)
                                    com.buct.course.ui.system.TopBarActionRail(
                                        spacing = 4.dp,
                                        modifier = Modifier.padding(end = 8.dp)
                                    ) {
                                        // 三枚常驻在组里，收完也不摘：摘掉 composable 会让
                                        // spacedBy 的 4dp 在同一帧消失，刷新芯片往右跳一格。
                                        // presence = 0 的芯片零宽零绘制，也已被排除在融合之外。
                                        action(
                                            index = 0,
                                            icon = Icons.Default.Search,
                                            contentDescription = "搜索",
                                            onClick = { isSearchActive = true },
                                            presence = searchPresence
                                        )
                                        action(
                                            index = 1,
                                            contentDescription = if (busy) "正在刷新" else "刷新",
                                            onClick = { if (showSelectedCourses) selectedRevision++ else loadCourses() },
                                            enabled = !busy
                                        ) {
                                            com.buct.course.ui.system.AnimatedLineIcon(
                                                com.buct.course.ui.system.AnimatedIconSpec.Refresh,
                                                Modifier.size(com.buct.course.ui.system.TopBarLayoutMetrics.IconSize),
                                                state = if (busy) com.buct.course.ui.system.IconVisualState.Running
                                                    else com.buct.course.ui.system.IconVisualState.Idle)
                                        }
                                        // 筛选入口从"列表上方那条居中把手"搬到这里：
                                        // 把手是抽屉的语言，也白吃一条 36dp 横带。
                                        action(
                                            index = 2,
                                            contentDescription = "筛选",
                                            onClick = { showFilterPanel = !showFilterPanel },
                                            presence = filterPresence
                                        ) {
                                            FilterActionContent(activeCount = activeFilterCount, expanded = showFilterPanel,
                                                onAnchor = { filterAnchor = it })
                                        }
                                    }
                                },
                                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                                    containerColor = Color.Transparent
                                )
                            )
                        }
                    }
                }
                // 底部柔和渐变线（仅回退路径显示）
                if (!topBarUseGlass) {
                    com.buct.course.ui.system.SystemDivider(alpha = 0.6f)
                }
                }
            }
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize().padding(paddingValues).moduleEntrance(1)) {
            AnimatedContent(
                targetState = showSelectedCourses,
                transitionSpec = {
                    if (targetState) {
                        // 进入已选课程：从右向左滑入
                        (slideInHorizontally { width -> width } + fadeIn()).togetherWith(
                            slideOutHorizontally { width -> -width / 4 } + fadeOut())
                    } else {
                        // 返回可选课程：从左向右滑入
                        (slideInHorizontally { width -> -width } + fadeIn()).togetherWith(
                            slideOutHorizontally { width -> width / 4 } + fadeOut())
                    }
                },
                label = "CourseViewSwitch"
            ) { targetShowSelected ->
                if (targetShowSelected) {
                    SelectedCoursesRoute(selectedRevision) { selectedLoading = it }
                } else {
                    CourseListScreen(
                        courses = visibleCourses,
                        categoryNames = categoryNames,
                        selectedCategory = activeCategory,
                        onCategorySelected = { name ->
                            if (name != activeCategory) {
                                exitMultiSelectMode()
                                selectedCourseForDetails = null
                                showFilterPanel = false
                                category.value = name
                            }
                        },
                        hasSearchQuery = searchQuery.isNotBlank(),
                        catalogMessage = catalogError ?: if (activeCategory.orEmpty() in failedCategories)
                            "当前分类加载不完整，请下拉刷新" else null,
                        detailsGeneration = detailRevision,
                        isDetailsReady = isDetailsReady,
                        detailErrors = detailErrors,
                        isLoading = isLoading || isFilterLoading,
                        onRefresh = { loadCourses() },
                        onSearch = { searchQuery = it },
                        onCourseSelect = { selectedCourseForDetails = it },
                        onAutoGrab = { selectedCourseForDetails = it },
                        onFetchDetails = ::fetchDetailsForClasses,
                        onBatchSelect = { /* 处理在 Route 层的 FAB 中 */ },
                        isBatchSelecting = isBatchSelecting,
                        onAddToQueue = add@ { course ->
                            if (!canEditTask()) return@add
                            if (isDemoMode) {
                                val added = DemoData.addToGrabQueue(course)
                                GlassToaster.show(if (added) "已加入演示抢课队列：${course.name}" else "已经在演示队列中：${course.name}")
                            } else {
                                val success = SmartSelector.getInstance().addToQueue(course)
                                if (success) {
                                grabPrefs.edit().putBoolean("fuzzy_match_mode_$routeAccountKey", false).apply()
                                // 🔧 重置该课程在 UI 中的状态，防止显示之前的抢课结果
                                try {
                                    val prefs = context.getSharedPreferences("grab_pro_prefs", Context.MODE_PRIVATE)
                                    val statusKey = "queue_item_statuses_${UserManager.getInstance().currentAccountStorageKey}"
                                    val savedStatuses = prefs.getString(statusKey, "") ?: ""
                                    val courseKey = "${course.name ?: ""}_${course.teacher ?: ""}_${course.time ?: ""}"
                                    
                                    val statusMap = mutableMapOf<String, String>()
                                    if (savedStatuses.isNotEmpty()) {
                                        savedStatuses.split(";").forEach { pair ->
                                            val parts = pair.split("=")
                                            if (parts.size == 2) statusMap[parts[0]] = parts[1]
                                        }
                                    }
                                    statusMap[courseKey] = "WAITING"
                                    
                                    val newSaved = statusMap.entries.joinToString(";") { "${it.key}=${it.value}" }
                                    prefs.edit().putString(statusKey, newSaved).apply()
                                } catch (e: Exception) {
                                    Log.e("CourseListRoute", "Error resetting queue status: ${e.message}")
                                }
                                
                                GlassToaster.show("已加入抢课队列：${course.name}")
                            } else {
                                GlassToaster.show("已经在队列中：${course.name}")
                            }
                            }
                        },
                        onSetTargetCourse = target@ { course ->
                            if (!canEditTask()) return@target
                            if (isDemoMode) {
                                GlassToaster.show("演示目标课程：${course.name}")
                            } else {
                                SmartSelector.getInstance().setTargetCourse(course)
                                grabPrefs.edit().putBoolean("fuzzy_match_mode_$routeAccountKey", false).apply()
                                GlassToaster.show("已设为目标课程：${course.name}")
                            }
                        },
                        trackedCourse = tracked,
                        onOpenWorkbench = if (onOpenWorkbench != null) ::showTracking else null,
                        onSetFuzzyMatchTarget = { courseId, courseName, xkkzId, kklxdm ->
                            track(TrackedCourse(courseId, courseName, xkkzId, kklxdm))
                        },
                        isMultiSelectMode = isMultiSelectMode,
                        selectedClassIds = selectedClassIds,
                        onToggleSelection = { classId, isSelected ->
                            selectedClassIds = if (isSelected) {
                                selectedClassIds - classId
                            } else {
                                selectedClassIds + classId
                            }
                        },
                        onEnterMultiSelect = { classId ->
                            isMultiSelectMode = true
                            selectedClassIds = setOf(classId)
                        },
                        // 筛选相关
                        showFilterPanel = showFilterPanel,
                        filterAnchor = filterAnchor,
                        onToggleFilterPanel = { showFilterPanel = !showFilterPanel },
                        activeFilter = activeFilter,
                        draftFilter = draftFilter,
                        onDraftFilterChange = { draftFilter = it },
                        onFilterApply = { onFilterApply(draftFilter) },
                        onFilterClear = onFilterClear,
                        isFilterLoading = isFilterLoading,
                        isFilterOptionsLoading = isFilterOptionsLoading,
                        filterOptionsMessage = filterOptionsMessage,
                        filterCategories = filterCategories
                    )
                }
            }

            selectedCourseForDetails?.let { course ->
                val reason = course.viewOnlyReason()
                val full = !course.isSelected && course.isFullClass()
                val alreadyTracked = tracked?.matches(course) == true
                val canSelect = !course.isSelected && reason == null && !full
                SystemDialog(
                    onDismissRequest = { selectedCourseForDetails = null },
                    title = {
                        Text(course.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    },
                    confirmButton = {
                        SystemPrimaryButton(
                            text = when {
                                full && !alreadyTracked -> "跟踪整门课"
                                full && onOpenWorkbench != null -> "去工作台"
                                !canSelect -> "关闭"
                                isDemoMode -> "立即抢课"
                                else -> "确认选课"
                            },
                            onClick = {
                                selectedCourseForDetails = null
                                if (full) {
                                    track(TrackedCourse(course.courseId, course.name, course._xkkz_id, course.kklxdm))
                                } else if (canSelect) performSelection(course)
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    dismissButton = if (!canSelect && !full) null else ({
                        SystemSecondaryButton(
                            text = if (isDemoMode && canSelect) "加入队列" else "取消",
                            onClick = {
                                selectedCourseForDetails = null
                                if (isDemoMode && canSelect) {
                                    val added = DemoData.addToGrabQueue(course)
                                    GlassToaster.show(if (added) "已加入演示抢课队列" else "已经在演示队列中")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    })
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (course.jxbmc.isNotBlank()) Text("教学班　${course.jxbmc}")
                        Text("教师　${course.teacher.ifBlank { "暂未公布" }}")
                        Text("上课时间\n${course.time.takeUnless { it.isBlank() || it == "--" } ?: "暂未安排"}")
                        Text("上课地点\n${course.location.takeUnless { it.isBlank() || it == "--" } ?: "暂未安排"}")
                        Text("已选 / 容量　${course.selected} / ${course.capacity.takeIf { it > 0 } ?: "--"}")
                        for ((field, label) in listOf("kkxymc" to "开课学院", "kclbmc" to "课程类别",
                            "kcxzmc" to "课程性质", "jxms" to "教学模式", "skfsmc" to "授课方式")) {
                            course.completeParams[field]?.takeIf { it.isNotBlank() && it != "--" }?.let {
                                Text("$label　$it")
                            }
                        }
                        if (full) Text("本教学班已满。跟踪范围是本课程的所有教学班，需在工作台另行启动。")
                        course.selectionWindow()?.let { Text("选课时间\n$it") }
                        when {
                            course.isSelected -> Text("已选", fontWeight = FontWeight.SemiBold)
                            reason != null -> Text("禁选 · $reason", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // 底部 accessory 玻璃胶囊：多选批量抢课（替代 FAB）
            androidx.compose.animation.AnimatedVisibility(
                visible = isMultiSelectMode && selectedClassIds.isNotEmpty() && !showSelectedCourses,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = com.buct.course.ui.system.LocalAppOverlayBottomInset.current),
                enter = slideInVertically { it * 2 } + fadeIn(),
                exit = slideOutVertically { it * 2 } + fadeOut()
            ) {
                com.buct.course.ui.system.LiquidButton(
                    onClick = {
                        val selected = visibleCourses.filter {
                            it.catalogSelectionKey() in selectedClassIds && !it.isSelected && it.viewOnlyReason() == null
                        }
                        scope.launch {
                            performBatchSelection(selected)
                            exitMultiSelectMode()
                        }
                    },
                    style = com.buct.course.ui.system.LiquidButtonStyle.SolidTinted,
                    tint = Color(0xFF34C759),
                    shape = com.kyant.shapes.Capsule(),
                    minHeight = 52.dp,
                    horizontalPadding = 24.dp
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "批量抢课 (${selectedClassIds.size})",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/**
 * 顶栏筛选钮的内容：漏斗图标 + 数量角标。
 *
 * 角标贴在 34dp 方形容器的右上角——圆形玻璃面是这个方形的内切圆，所以那个角本来就在
 * 玻璃之外，角标落在那里读起来正是 iOS 的角标。不要再往容器外 offset：
 * 芯片组间距只有 4dp，越界就会压到隔壁那枚。
 */
@Composable
internal fun FilterActionContent(activeCount: Int, expanded: Boolean, onAnchor: (androidx.compose.ui.geometry.Offset) -> Unit) {
    val active = activeCount > 0
    Box(modifier = Modifier.size(com.buct.course.ui.system.TopBarLayoutMetrics.TouchTarget)
        .onGloballyPositioned { onAnchor(it.boundsInWindow().center) }, contentAlignment = Alignment.Center) {
        com.buct.course.ui.system.AnimatedLineIcon(
            spec = com.buct.course.ui.system.AnimatedIconSpec.Filter,
            state = if (expanded) com.buct.course.ui.system.IconVisualState.Expanded else com.buct.course.ui.system.IconVisualState.Idle,
            modifier = Modifier.size(com.buct.course.ui.system.TopBarLayoutMetrics.IconSize),
            tint = if (active) NeuPrimary else androidx.compose.material3.LocalContentColor.current
        )
        com.buct.course.ui.system.FilterCountBadge(activeCount,
            Modifier.align(Alignment.TopEnd).padding(top = 1.dp, end = 1.dp))
    }
}

// Logic for selection
private class CourseSelectionLogic(
    val context: android.content.Context,
    val school: SchoolConfig,
    val baseParams: Map<String, String>?,
    val accountKey: String? = null
) {
    private val session = UserManager.getInstance().sessionState.token
    private fun isCurrentAccount(): Boolean {
        return UserManager.getInstance().sessionState.isCurrent(session) &&
            (accountKey == null || session.accountStorageKey == accountKey)
    }

    private fun postToCurrentAccount(action: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (isCurrentAccount()) action()
        }
    }

    // 选课详情解析结果（与Web版 selectionDetails 结构一致）
    data class SelectionDetails(
        val doJxbId: String,
        val njdmId: String,
        val zyhId: String,
        val rlkz: String,
        val rlzlkz: String,
        val sxbj: String,
        val xxkbj: String,
        val cxbj: String,
        val xkxnm: String,
        val xkxqm: String,
        val jcxxId: String,  // Web版使用的关键参数
        val xkkzId: String
    )
    
    fun performSelection(course: Course) {
        if (!isCurrentAccount()) return
        if (course.courseId.isNullOrEmpty()) {
            GlassToaster.show("缺少课程ID")
            return
        }

        // 🔧 完整参数构建（与 Web 版 course-api.ts fetchSelectionDetails 一致）
        val kklxdm = course.kklxdm?.takeIf { it.isNotEmpty() } ?: baseParams?.get("kklxdm") ?: "01"
        val xkkzKey = CourseNameKit.detectXkkzKey(baseParams)
        val xkkz_id = course._xkkz_id?.takeIf { it.isNotEmpty() } ?: CourseNameKit.resolveIndexXkkz(baseParams)
        val njdm_id = baseParams?.get("njdm_id") ?: "2024"
        val zyh_id = baseParams?.get("zyh_id") ?: ""
        val rwlx = course._rwlx?.takeIf { it.isNotEmpty() } ?: baseParams?.get("rwlx") ?: "1"
        val xklc = course._xklc?.takeIf { it.isNotEmpty() } ?: baseParams?.get("xklc") ?: "2"
        val xkly = baseParams?.get("xkly") ?: "0"
        
        // 辅助函数：获取参数值（支持带后缀的字段）
        fun getParam(baseName: String): String {
            baseParams?.get(baseName)?.takeIf { it.isNotEmpty() }?.let { return it }
            for (i in 1..5) {
                baseParams?.get("${baseName}_$i")?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            return ""
        }
        
        // 构建完整的 POST body（与 Web 版一致，约40个参数）
        val formData = mutableMapOf<String, String>()
        
        formData["rwlx"] = rwlx
        formData["xkly"] = xkly
        formData["bklx_id"] = baseParams?.get("bklx_id") ?: "0"
        formData["sfkkjyxdxnxq"] = baseParams?.get("sfkkjyxdxnxq") ?: "0"
        formData["kzkcgs"] = baseParams?.get("kzkcgs") ?: "0"
        formData["xqh_id"] = getParam("xqh_id").ifEmpty { "1" }
        formData["jg_id"] = getParam("jg_id").ifEmpty { "05" }
        formData["zyh_id"] = zyh_id
        formData["zyfx_id"] = getParam("zyfx_id").ifEmpty { "wfx" }
        formData["txbsfrl"] = baseParams?.get("txbsfrl") ?: "0"
        formData["njdm_id"] = njdm_id
        formData["bh_id"] = getParam("bh_id")
        formData["xbm"] = getParam("xbm").ifEmpty { "1" }
        formData["xslbdm"] = getParam("xslbdm").ifEmpty { "421" }
        formData["mzm"] = getParam("mzm").ifEmpty { "01" }
        formData["xz"] = getParam("xz").ifEmpty { "4" }
        formData["ccdm"] = getParam("ccdm").ifEmpty { "3" }
        formData["xsbj"] = getParam("xsbj").ifEmpty { "0" }
        formData["sfkknj"] = baseParams?.get("sfkknj") ?: "0"
        formData["gnjkxdnj"] = baseParams?.get("gnjkxdnj") ?: "0"
        formData["sfkkzy"] = baseParams?.get("sfkkzy") ?: "0"
        formData["kzybkxy"] = baseParams?.get("kzybkxy") ?: "0"
        formData["sfznkx"] = baseParams?.get("sfznkx") ?: "0"
        formData["zdkxms"] = baseParams?.get("zdkxms") ?: "0"
        formData["sfkxq"] = baseParams?.get("sfkxq") ?: course._sfkxq ?: "0"
        formData["sfkcfx"] = baseParams?.get("sfkcfx") ?: "0"
        formData["bbhzxjxb"] = baseParams?.get("bbhzxjxb") ?: "0"
        formData["kkbk"] = baseParams?.get("kkbk") ?: "0"
        formData["kkbkdj"] = baseParams?.get("kkbkdj") ?: "0"
        formData["bklbkcj"] = baseParams?.get("bklbkcj") ?: "0"
        formData["xkxnm"] = getParam("xkxnm").ifEmpty { "2025" }
        formData["xkxqm"] = getParam("xkxqm").ifEmpty { "12" }
        formData["xkxskcgskg"] = baseParams?.get("xkxskcgskg") ?: course._xkxskcgskg ?: "0"
        formData["rlkz"] = baseParams?.get("rlkz") ?: "0"
        formData["cdrlkz"] = baseParams?.get("cdrlkz") ?: "0"
        formData["rlzlkz"] = baseParams?.get("rlzlkz") ?: "1"
        formData["kklxdm"] = kklxdm
        formData["kch_id"] = course.courseId!!
        formData["jxbzcxskg"] = baseParams?.get("jxbzcxskg") ?: "0"
        formData["xklc"] = xklc
        formData[xkkzKey] = xkkz_id
        formData["cxbj"] = baseParams?.get("cxbj") ?: "0"
        formData["fxbj"] = baseParams?.get("fxbj") ?: "0"
        
        val postBody = formData.entries.joinToString("&") { "${it.key}=${it.value}" }
        
        android.util.Log.d("CourseSelectionLogic", "选课详情请求参数数量: ${formData.size}")
        android.util.Log.d("CourseSelectionLogic", "选课参数: xkkz_id=$xkkz_id, kklxdm=$kklxdm")

        CourseApiClient.getInstance().fetchCourseSelectionDetails(school, postBody,
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    postToCurrentAccount {
                        GlassToaster.show("获取选课详情失败：${e.message}")
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val json = response.body?.string() ?: ""
                    if (!isCurrentAccount()) return
                    android.util.Log.d("CourseSelectionLogic", "选课详情响应(前500字符): ${json.take(500)}")
                    // 🔧 传入 course.classId 以匹配正确的教学班
                    val details = parseSelectionDetails(json, njdm_id, zyh_id, xkkz_id, course.classId)

                    if (details == null) {
                        postToCurrentAccount {
                            GlassToaster.show("获取选课参数失败")
                        }
                        return
                    }

                    if (!isCurrentAccount()) return
                    executeSelectionWithDetails(school, course, details, kklxdm, rwlx, xklc, xkkzKey)
                }
            }
        )
    }
    // 完整的3步选课流程（与Web版 selectCourseWithVerification 完全一致）
    fun performSelectionSync(course: Course): Boolean {
        if (!isCurrentAccount()) return false
        val xkkzKey = CourseNameKit.detectXkkzKey(baseParams)
        val xkkz_id = course._xkkz_id ?: CourseNameKit.resolveIndexXkkz(baseParams)
        val njdm_id = course.njdm_id ?: baseParams?.get("njdm_id") ?: "2024"
        val zyh_id = course.zyh_id ?: baseParams?.get("zyh_id") ?: ""
        val kklxdm = course.kklxdm ?: baseParams?.get("kklxdm") ?: "01"
        val xqh_id = baseParams?.get("xqh_id") ?: ""
        val jg_id = baseParams?.get("jg_id") ?: ""
        val rwlx = course._rwlx?.ifEmpty { baseParams?.get("rwlx") } ?: "1"
        val xklc = course._xklc?.ifEmpty { baseParams?.get("xklc") } ?: "2"
        
        android.util.Log.d("CourseSelectionLogic", "=== 开始3步选课流程 (Web版兼容) ===")
        android.util.Log.d("CourseSelectionLogic", "课程: ${course.name} (${course.courseId})")
        android.util.Log.d("CourseSelectionLogic", "🔍 course.classId='${course.classId}', course.doJxbId='${course.doJxbId}'")
        
        // Step 0: 获取页面隐藏参数 (Web版 getPageHiddenParams)
        android.util.Log.d("CourseSelectionLogic", "Step 0: 获取页面隐藏参数...")
        val hiddenParamsHtml = CourseApiClient.getInstance().fetchPageHiddenParamsSync(school)
        val hiddenParams = parseHiddenParams(hiddenParamsHtml ?: "")
        if (!isCurrentAccount()) return false
        android.util.Log.d("CourseSelectionLogic", "隐藏参数: $hiddenParams")
        
        // 合并隐藏参数（优先使用课程数据中的参数）
        val finalNjdmId = if (njdm_id.isNotEmpty()) njdm_id else hiddenParams["njdm_id"] ?: "2024"
        val finalZyhId = if (zyh_id.isNotEmpty()) zyh_id else hiddenParams["zyh_id"] ?: ""
        val finalXqhId = if (xqh_id.isNotEmpty()) xqh_id else hiddenParams["xqh_id"] ?: ""
        val finalJgId = if (jg_id.isNotEmpty()) jg_id else hiddenParams["jg_id"] ?: ""
        
        // 🔧 构建完整的 POST body（与异步版 performSelection 和 Web 版一致，约40个参数）
        fun getParam(baseName: String): String {
            hiddenParams[baseName]?.takeIf { it.isNotEmpty() }?.let { return it }
            baseParams?.get(baseName)?.takeIf { it.isNotEmpty() }?.let { return it }
            for (i in 1..5) {
                hiddenParams["${baseName}_$i"]?.takeIf { it.isNotEmpty() }?.let { return it }
                baseParams?.get("${baseName}_$i")?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            return ""
        }
        
        val formData = mutableMapOf<String, String>()
        formData["rwlx"] = rwlx
        formData["xkly"] = hiddenParams["xkly"] ?: "0"
        formData["bklx_id"] = hiddenParams["bklx_id"] ?: "0"
        formData["sfkkjyxdxnxq"] = hiddenParams["sfkkjyxdxnxq"] ?: "0"
        formData["kzkcgs"] = hiddenParams["kzkcgs"] ?: "0"
        formData["xqh_id"] = finalXqhId.ifEmpty { "1" }
        formData["jg_id"] = finalJgId.ifEmpty { getParam("jg_id").ifEmpty { "05" } }
        formData["zyh_id"] = finalZyhId
        formData["zyfx_id"] = getParam("zyfx_id").ifEmpty { "wfx" }
        formData["txbsfrl"] = hiddenParams["txbsfrl"] ?: "0"
        formData["njdm_id"] = finalNjdmId
        formData["bh_id"] = getParam("bh_id")
        formData["xbm"] = getParam("xbm").ifEmpty { "1" }
        formData["xslbdm"] = getParam("xslbdm").ifEmpty { "421" }
        formData["mzm"] = getParam("mzm").ifEmpty { "01" }
        formData["xz"] = getParam("xz").ifEmpty { "4" }
        formData["ccdm"] = getParam("ccdm").ifEmpty { "3" }
        formData["xsbj"] = getParam("xsbj").ifEmpty { "0" }
        formData["sfkknj"] = hiddenParams["sfkknj"] ?: "0"
        formData["gnjkxdnj"] = hiddenParams["gnjkxdnj"] ?: "0"
        formData["sfkkzy"] = hiddenParams["sfkkzy"] ?: "0"
        formData["kzybkxy"] = hiddenParams["kzybkxy"] ?: "0"
        formData["sfznkx"] = hiddenParams["sfznkx"] ?: "0"
        formData["zdkxms"] = hiddenParams["zdkxms"] ?: "0"
        formData["sfkxq"] = hiddenParams["sfkxq"] ?: course._sfkxq ?: "0"
        formData["sfkcfx"] = hiddenParams["sfkcfx"] ?: "0"
        formData["bbhzxjxb"] = hiddenParams["bbhzxjxb"] ?: "0"
        formData["kkbk"] = hiddenParams["kkbk"] ?: "0"
        formData["kkbkdj"] = hiddenParams["kkbkdj"] ?: "0"
        formData["bklbkcj"] = hiddenParams["bklbkcj"] ?: "0"
        formData["xkxnm"] = getParam("xkxnm").ifEmpty { "2025" }
        formData["xkxqm"] = getParam("xkxqm").ifEmpty { "12" }
        formData["xkxskcgskg"] = hiddenParams["xkxskcgskg"] ?: course._xkxskcgskg ?: "0"
        formData["rlkz"] = hiddenParams["rlkz"] ?: "0"
        formData["cdrlkz"] = hiddenParams["cdrlkz"] ?: "0"
        formData["rlzlkz"] = hiddenParams["rlzlkz"] ?: "1"
        formData["kklxdm"] = kklxdm
        formData["kch_id"] = course.courseId ?: ""
        formData["jxbzcxskg"] = hiddenParams["jxbzcxskg"] ?: "0"
        formData["xklc"] = xklc
        formData[xkkzKey] = xkkz_id
        formData["cxbj"] = hiddenParams["cxbj"] ?: "0"
        formData["fxbj"] = hiddenParams["fxbj"] ?: "0"
        
        val detailsPostBody = formData.entries.joinToString("&") { "${it.key}=${it.value}" }
        
        // Step 1: 获取选课详情（包含加密的 jxb_id 和其他参数）
        android.util.Log.d("CourseSelectionLogic", "Step 1: 获取选课详情 (do_jxb_id)...")
        android.util.Log.d("CourseSelectionLogic", "Step 1 参数数量: ${formData.size}")
        val detailsResponse = CourseApiClient.getInstance().fetchCourseSelectionDetailsSync(
            school, detailsPostBody
        )
        if (!isCurrentAccount()) return false
        
        if (detailsResponse == null) {
            android.util.Log.e("CourseSelectionLogic", "Step 1 失败: 获取选课详情返回 null")
            return false
        }

        // 🔧 传入 course.classId 以匹配正确的教学班
        val details = parseSelectionDetails(detailsResponse, finalNjdmId, finalZyhId, xkkz_id, course.classId)
        if (details == null) {
            android.util.Log.e("CourseSelectionLogic", "Step 1 失败: 解析选课详情失败")
            return false
        }
        android.util.Log.d("CourseSelectionLogic", "Step 1 成功: do_jxb_id 长度=${details.doJxbId.length}")

        // Step 2: 执行选课
        android.util.Log.d("CourseSelectionLogic", "Step 2: 执行选课...")
        val postBody = buildSelectionBodyWithDetails(course, details, kklxdm, rwlx, xklc, xkkzKey)
        val result = CourseApiClient.getInstance().selectCourseSync(school, postBody)
        if (!isCurrentAccount()) return false
        
        val success = result != null && (result.contains("\"flag\":\"1\"") || result.contains("成功"))
        android.util.Log.d("CourseSelectionLogic", "Step 2 结果: success=$success, response=${result?.take(200)}")
        
        if (!success) {
            // 🔧 解析服务器返回的具体错误信息
            val errorMsg = parseServerErrorMessage(result)
            android.util.Log.e("CourseSelectionLogic", "Step 2 失败: $errorMsg")
            // 在主线程显示 Toast
            postToCurrentAccount {
                GlassToaster.show(errorMsg)
            }
            return false
        }
        
        if (!isCurrentAccount()) return false
        // Step 3: 验证选课结果 (Web版 verifyCourseSelection)
        android.util.Log.d("CourseSelectionLogic", "Step 3: 验证选课结果...")
        val verified = verifySelection(course.courseId ?: "")
        android.util.Log.d("CourseSelectionLogic", "Step 3 结果: verified=$verified")
        android.util.Log.d("CourseSelectionLogic", "=== 选课流程结束 ===")
        
        return success  // 即使验证失败，只要选课请求成功就返回true
    }
    
    // 🔧 解析服务器返回的错误信息
    private fun parseServerErrorMessage(json: String?): String {
        if (json.isNullOrEmpty()) return "服务器无响应"
        try {
            val obj = JSONObject(json)
            val msg = obj.optString("msg", "")
            if (msg.isNotEmpty()) return msg
            val flag = obj.optString("flag", "")
            if (flag == "0") return "选课失败"
        } catch (e: Exception) {
            // 不是 JSON，可能是 HTML 错误页面
            if (json.contains("<title>错误提示</title>")) {
                return "服务器返回错误页面"
            }
        }
        return "选课失败: ${json.take(100)}"
    }
    
    // 解析HTML页面中的隐藏参数
    private fun parseHiddenParams(html: String): Map<String, String> {
        val params = mutableMapOf<String, String>()
        try {
            // 使用正则表达式提取 input[type="hidden"] 的 name 和 value
            val pattern = java.util.regex.Pattern.compile(
                """<input[^>]*type\s*=\s*["']hidden["'][^>]*name\s*=\s*["']([^"']+)["'][^>]*value\s*=\s*["']([^"']*)["'][^>]*>""",
                java.util.regex.Pattern.CASE_INSENSITIVE
            )
            val matcher = pattern.matcher(html)
            while (matcher.find()) {
                val name = matcher.group(1)
                val value = matcher.group(2)
                if (name != null) {
                    params[name] = value ?: ""
                }
            }
            // 也尝试反向顺序 (value在name之前)
            val pattern2 = java.util.regex.Pattern.compile(
                """<input[^>]*value\s*=\s*["']([^"']*)["'][^>]*name\s*=\s*["']([^"']+)["'][^>]*>""",
                java.util.regex.Pattern.CASE_INSENSITIVE
            )
            val matcher2 = pattern2.matcher(html)
            while (matcher2.find()) {
                val value = matcher2.group(1)
                val name = matcher2.group(2)
                if (name != null && !params.containsKey(name)) {
                    params[name] = value ?: ""
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("CourseSelectionLogic", "parseHiddenParams error: ${e.message}")
        }
        return params
    }
    
    // 验证选课是否成功 (Web版 verifyCourseSelection)
    private fun verifySelection(courseId: String): Boolean {
        try {
            // 获取已选课程列表
            val selectedCoursesJson = CourseApiClient.getInstance().fetchSelectedCoursesSync(school, "")
            if (selectedCoursesJson == null) return false
            
            // 检查课程是否在已选列表中
            val arr = JSONArray(selectedCoursesJson)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val kchId = obj.optString("kch_id", "")
                if (kchId == courseId) {
                    android.util.Log.d("CourseSelectionLogic", "验证成功: 找到已选课程 $courseId")
                    return true
                }
            }
            android.util.Log.w("CourseSelectionLogic", "验证未通过: 未在已选列表中找到 $courseId")
        } catch (e: Exception) {
            android.util.Log.e("CourseSelectionLogic", "verifySelection error: ${e.message}")
        }
        return false
    }
    
    // 解析选课详情响应，提取所有必要参数（与Web版 executeCourseSelection 保持一致）
    // 🔧 修复：增加 classId 参数，匹配正确的教学班
    private fun parseSelectionDetails(json: String, defaultNjdmId: String, defaultZyhId: String, defaultXkkzId: String, targetClassId: String? = null): SelectionDetails? {
        try {
            val arr = JSONArray(json)
            if (arr.length() == 0) return null
            
            android.util.Log.d("CourseSelectionLogic", "=== 开始匹配教学班 ===")
            android.util.Log.d("CourseSelectionLogic", "目标 classId: '$targetClassId' (长度: ${targetClassId?.length ?: 0})")
            android.util.Log.d("CourseSelectionLogic", "响应包含 ${arr.length()} 个教学班")
            
            // 🔧 查找匹配的教学班（优先按 classId 匹配，否则取第一个）
            var targetObj: JSONObject? = null
            
            if (!targetClassId.isNullOrEmpty()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val jxbId = obj.optString("jxb_id", "")
                    val doJxbId = obj.optString("do_jxb_id", "")
                    
                    android.util.Log.d("CourseSelectionLogic", "[$i] jxb_id='$jxbId', do_jxb_id='$doJxbId'")
                    android.util.Log.d("CourseSelectionLogic", "[$i] 比较: jxbId==targetClassId:${jxbId == targetClassId}, doJxbId==targetClassId:${doJxbId == targetClassId}")
                    
                    // 尝试多种匹配方式
                    if (jxbId == targetClassId || doJxbId == targetClassId) {
                        targetObj = obj
                        android.util.Log.d("CourseSelectionLogic", "✅ 找到匹配教学班: index=$i, jxb_id=$jxbId")
                        break
                    }
                }
            }
            
            // 没有匹配到则取第一个
            val obj = targetObj ?: arr.getJSONObject(0)
            if (targetObj == null) {
                android.util.Log.w("CourseSelectionLogic", "⚠️ 未匹配到 classId=$targetClassId，使用第一个教学班")
            }
            
            // 提取加密的 jxb_id（Web版通常是100+字符的长字符串，但有时是32字符的短ID也可用）
            var doJxbId = obj.optString("do_jxb_id", "")
            if (doJxbId.isEmpty()) {
                doJxbId = obj.optString("jxb_id", "")
            }
            
            // 与 Web 版一致：短 ID 警告但继续执行，不直接失败
            if (doJxbId.isEmpty()) {
                android.util.Log.e("CourseSelectionLogic", "jxb_id 为空，无法选课")
                return null
            }
            if (doJxbId.length < 50) {
                android.util.Log.w("CourseSelectionLogic", "⚠️ jxb_id 长度较短 (${doJxbId.length}字符)，可能是短ID，强制继续...")
            } else {
                android.util.Log.d("CourseSelectionLogic", "✅ jxb_id 验证通过，长度: ${doJxbId.length}字符")
            }
            
            // 提取所有参数（与Web版 executeCourseSelection 完全一致）
            return SelectionDetails(
                doJxbId = doJxbId,
                njdmId = obj.optString("njdm_id", defaultNjdmId),
                zyhId = obj.optString("zyh_id", defaultZyhId),
                rlkz = obj.optString("rlkz", "0"),
                rlzlkz = obj.optString("rlzlkz", "1"),
                sxbj = obj.optString("sxbj", "1"),
                xxkbj = obj.optString("xxkbj", "0"),
                cxbj = obj.optString("cxbj", "0"),
                xkxnm = obj.optString("xkxnm", "2025"),
                xkxqm = obj.optString("xkxqm", "12"),
                jcxxId = obj.optString("jcxx_id", ""),  // Web版使用的关键参数
                // 🔧 兼容正方 V9：详情响应字段可能是 xkkz_xh 而非 xkkz_id
                xkkzId = obj.optString("xkkz_id", "").ifEmpty { obj.optString("xkkz_xh", "") }.ifEmpty { defaultXkkzId }
            )
        } catch (e: Exception) { 
            android.util.Log.e("CourseSelectionLogic", "parseSelectionDetails error: ${e.message}")
        }
        return null
    }
    
    private fun executeSelectionWithDetails(
        school: SchoolConfig, course: Course, details: SelectionDetails,
        kklxdm: String, rwlx: String, xklc: String,
        xkkzKey: String = "xkkz_id"
    ) {
         if (!isCurrentAccount()) return
         val postBody = buildSelectionBodyWithDetails(course, details, kklxdm, rwlx, xklc, xkkzKey)

         CourseApiClient.getInstance().selectCourse(school, postBody, object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                postToCurrentAccount {
                    GlassToaster.show("请求失败：${e.message}")
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val result = response.body?.string() ?: ""
                val success = result.contains("\"flag\":\"1\"") || result.contains("成功")
                
                postToCurrentAccount {
                    if (success) {
                        GlassToaster.show("选课请求已提交，请刷新列表确认")
                    } else {
                        // 🔧 直接显示服务器返回的错误信息
                        val errorMsg = parseServerErrorMessage(result)
                        GlassToaster.show(errorMsg)
                    }
                }
            }
        })
    }
    
    // 构建选课请求体（完全匹配Web版 executeCourseSelection 的参数顺序和格式）
    private fun buildSelectionBodyWithDetails(
        course: Course, details: SelectionDetails,
        kklxdm: String, rwlx: String, xklc: String,
        xkkzKey: String = "xkkz_id"
    ): String {
        // 优先使用课程数据中保存的参数（与Web版一致）
        val finalRwlx = if (course._rwlx?.isNotEmpty() == true) course._rwlx else rwlx
        val finalXklc = if (course._xklc?.isNotEmpty() == true) course._xklc else xklc
        val finalXkkzId = if (course._xkkz_id?.isNotEmpty() == true) course._xkkz_id else details.xkkzId
        val finalNjdmId = if (course.njdm_id?.isNotEmpty() == true) course.njdm_id else details.njdmId
        val finalZyhId = if (course.zyh_id?.isNotEmpty() == true) course.zyh_id else details.zyhId
        val finalKklxdm = if (course.kklxdm?.isNotEmpty() == true) course.kklxdm else kklxdm
        
        // 构建请求体（参数顺序与Web版 executeCourseSelection 完全一致）
        val sb = StringBuilder()
        sb.append("jxb_ids=").append(details.doJxbId)
        sb.append("&kch_id=").append(course.courseId)
        sb.append("&kcmc=(").append(course.courseId).append(")").append(course.name ?: "")
        sb.append("&rwlx=").append(finalRwlx)
        sb.append("&rlkz=").append(details.rlkz)
        sb.append("&rlzlkz=").append(details.rlzlkz)
        sb.append("&sxbj=").append(details.sxbj)
        sb.append("&xxkbj=").append(details.xxkbj)
        sb.append("&qz=0")  // qz 参数保持硬编码，与Web版一致
        sb.append("&cxbj=").append(details.cxbj)
        sb.append("&").append(xkkzKey).append("=").append(finalXkkzId)
        sb.append("&njdm_id=").append(finalNjdmId)
        sb.append("&zyh_id=").append(finalZyhId)
        sb.append("&kklxdm=").append(finalKklxdm)
        sb.append("&xklc=").append(finalXklc)
        sb.append("&xkxnm=").append(details.xkxnm)
        sb.append("&xkxqm=").append(details.xkxqm)
        sb.append("&jcxx_id=").append(details.jcxxId)  // Web版使用的关键参数
        return sb.toString()
    }
}
