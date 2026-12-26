package com.buct.course.ui.route

import com.buct.course.ui.system.GlassToaster
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.buct.course.schedule.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.fragment.app.FragmentActivity
import com.buct.course.demo.DemoData
import com.buct.course.academic.AcademicGatewayFactory
import com.buct.course.academic.AcademicStudyBridge
import com.buct.course.manager.ScheduleSettingsManager
import com.buct.course.manager.UserManager
import com.buct.course.network.CourseApiClient
import com.buct.course.ui.screen.PeriodTimeUi
import com.buct.course.ui.screen.ScheduleCourseUi
import com.buct.course.ui.screen.ScheduleScreen
import com.buct.course.ui.screen.EmptyClassroomDialog
import com.buct.course.ui.screen.ScheduleSettingsScreen
import com.buct.course.ui.system.DisablePlatformDialogDim
import com.buct.course.ui.system.SystemDialog
import com.buct.course.ui.system.SystemPrimaryButton
import com.buct.course.ui.theme.MotionDuration
import com.buct.course.ui.theme.MotionEasing
import com.buct.course.ui.theme.MotionSpring
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.buct.course.network.academicSchedule
import com.buct.course.network.SessionExpiredException
import org.json.JSONObject
import java.util.Calendar
import com.buct.course.utils.ICalExporter

private const val ScheduleRouteSnapshotMaxAgeMs = 5 * 60 * 1000L

/** 保留课表数据状态，但页面 Composition 与玻璃图层仍在切走时立即释放。 */
private data class EmptyClassroomRequest(val week: Int, val day: Int, val period: Int)

private data class ScheduleRouteSnapshot(
    val savedAtMs: Long,
    val currentWeek: Int,
    val courses: List<ScheduleCourseUi>,
    val periodTimes: List<PeriodTimeUi>,
    val periodCount: Int,
    val semesterIndex: Int,
    val termId: String = "",
    /** 当前浏览的学年/学期 id（不只是已加载成功的那一个）。 */
    val selectedTermId: String = "",
    val appliedCalendar: String? = null
)

private object ScheduleRouteMemoryCache {
    private val snapshots = mutableMapOf<String, ScheduleRouteSnapshot>()

    fun get(accountKey: String): ScheduleRouteSnapshot? = snapshots[accountKey]?.takeIf {
        System.currentTimeMillis() - it.savedAtMs <= ScheduleRouteSnapshotMaxAgeMs
    }

    fun put(accountKey: String, snapshot: ScheduleRouteSnapshot) {
        snapshots[accountKey] = snapshot
    }
}

/** 每次以当前教务快照为准，单独重建本地课程。调课、停课都不能从上次显示列表补回旧行。 */
internal fun mergeScheduleCourses(
    currentList: List<ScheduleCourseUi>,
    customCourses: List<ScheduleSettingsManager.CustomCourse>,
    overrides: Map<String, ScheduleSettingsManager.CourseOverride>,
    courseColors: List<Color>
): List<ScheduleCourseUi> {
    val customUi = customCourses.map { cc ->
        ScheduleCourseUi(
            name = cc.name, teacher = cc.teacher, location = cc.location, day = cc.day,
            startPeriod = cc.startPeriod, endPeriod = cc.endPeriod, weeks = cc.weeks,
            color = courseColors[ScheduleIdentity.colorIndex("custom:${cc.id}", courseColors.size)], isCustom = true, customId = cc.id
        )
    }
    val nonCustom = currentList.filter { !it.isCustom }.map { course ->
        overrides[course.id]?.let { override ->
            course.copy(
                name = override.name,
                teacher = override.teacher,
                location = override.location,
                day = override.day,
                startPeriod = override.startPeriod,
                endPeriod = override.endPeriod,
                weeks = override.weeks
            )
        } ?: course
    }
    return nonCustom + customUi
}

@Composable
fun ScheduleRoute() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDemoMode = remember { UserManager.getInstance().isDemoMode }
    val routeAccountKey = remember { UserManager.getInstance().currentAccountStorageKey }
    val sessions = UserManager.getInstance().sessionState
    val session by sessions.state.collectAsState()
    val requests = remember { com.buct.course.manager.SessionRequestGate(sessions) }
    var showAccountSwitcher by remember { mutableStateOf(false) }
    // 选中的「朋友的课表」（本地文件 id），非空时课表页展示对方的课表（只读）
    var viewingFriendId by rememberSaveable { mutableStateOf<String?>(null) }
    val savedAccounts = remember(routeAccountKey, showAccountSwitcher) {
        runCatching { UserManager.getInstance().savedAccounts }.getOrNull().orEmpty()
    }
    val accountLabel = remember(routeAccountKey) {
        UserManager.getInstance().studentName?.takeIf { it.isNotBlank() } ?: "切换账号"
    }
    fun switchAccount(key: String) {
        showAccountSwitcher = false
        viewingFriendId = null
        val user = UserManager.getInstance()
        if (key == user.currentAccountKey) return
        // 切号前取消在途请求，避免旧账号的响应写进新账号的缓存
        requests.cancelAll()
        if (user.switchToAccount(key)) {
            com.buct.course.ui.system.GlassToaster.show("已切换账号")
        } else {
            com.buct.course.ui.system.GlassToaster.show("账号切换失败，请重新登录")
        }
    }
    DisposableEffect(requests) { onDispose { requests.cancelAll() } }
    val restoredSnapshot = remember(routeAccountKey) {
        ScheduleRouteMemoryCache.get(routeAccountKey)
    }
    var hasInitializedRoute by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot != null)
    }
    // State
    var currentWeek by rememberSaveable(routeAccountKey) {
        mutableIntStateOf(restoredSnapshot?.currentWeek ?: 1)
    }
    var courses by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.courses ?: emptyList())
    }
    var isLoading by remember { mutableStateOf(false) }
    var loadError by remember(routeAccountKey) { mutableStateOf("") }
    var studyLoadJob by remember(routeAccountKey) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var periodTimes by remember(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.periodTimes ?: emptyList())
    }
    var periodCount by remember(routeAccountKey) {
        mutableIntStateOf(restoredSnapshot?.periodCount ?: 12)
    }
    var selectedTermId by rememberSaveable(routeAccountKey) {
        mutableStateOf(restoredSnapshot?.selectedTermId ?: restoredSnapshot?.termId.orEmpty())
    }
    // 课表视图：日视图（只看当天）/ 周视图（整周）
    var dayView by rememberSaveable(routeAccountKey) { mutableStateOf(false) }
    var selectedDay by rememberSaveable(routeAccountKey) { mutableIntStateOf(0) }
    
    // Dialog State
    var showSettingsDialog by rememberSaveable { mutableStateOf(false) }
    var detailId by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var detailSourceBounds by remember(routeAccountKey) { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var emptyClassroomRequest by remember { mutableStateOf<EmptyClassroomRequest?>(null) }
    var editingId by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var editingOverrideId by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var resolvedTermId by rememberSaveable(routeAccountKey) { mutableStateOf(restoredSnapshot?.termId.orEmpty()) }
    var appliedCalendar by rememberSaveable(routeAccountKey) { mutableStateOf(restoredSnapshot?.appliedCalendar) }
    var notificationCourseJson by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var settingsTermOverride by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var deletedCourseJson by rememberSaveable(routeAccountKey) { mutableStateOf<String?>(null) }
    var deletedRemindersJson by rememberSaveable(routeAccountKey) { mutableStateOf("[]") }
    var undoDeadline by rememberSaveable(routeAccountKey) { mutableLongStateOf(0L) }
    
    // Managers
    val settingsManager = remember { ScheduleSettingsManager.getInstance().apply { init(context) } }
    val scheduleCache = remember(context) {
        ScheduleCacheStore(context, context.getSharedPreferences("schedule_cache", android.content.Context.MODE_PRIVATE))
    }
    val calendarTermId by produceState(com.buct.course.academic.AcademicStudyReader.calendarTerm().id) {
        while (true) {
            kotlinx.coroutines.delay(60_000L)
            value = com.buct.course.academic.AcademicStudyReader.calendarTerm().id
        }
    }
    val currentTerm = remember(routeAccountKey, session.token, calendarTermId) {
        val school = UserManager.getInstance().currentSchool
        if (school != null) scheduleCache.currentTerm(routeAccountKey, school.id)
        else com.buct.course.academic.AcademicStudyReader.calendarTerm()
    }
    // 冷启动 / 进程重建 / App 挂在后台跨学期时：如果之前停留在旧「本学期」，校历进入新学期后自动跟随；
    // 用户手动回看其他学年/学期的选择不会被覆盖。
    var knownCurrentTermId by rememberSaveable(routeAccountKey) { mutableStateOf(currentTerm.id) }
    LaunchedEffect(currentTerm.id) {
        if (currentTerm.id != knownCurrentTermId) {
            if (selectedTermId.isBlank() || selectedTermId == knownCurrentTermId) {
                selectedTermId = currentTerm.id
            }
            knownCurrentTermId = currentTerm.id
        }
    }
    val selectedTerm = remember(selectedTermId, currentTerm) {
        val valid = Regex("""\d{4}-\d{4}-[1-3]""")
        if (selectedTermId.matches(valid)) com.buct.course.academic.AcademicTerm(selectedTermId) else currentTerm
    }
    val semesterIndex = (selectedTerm.semester - 1).coerceIn(0, 2)
    val academicYears = remember(currentTerm, selectedTerm.year) {
        ((currentTerm.year downTo currentTerm.year - 4) + selectedTerm.year)
            .distinct()
            .sortedDescending()
    }
    val reminderScheduler = remember(context) { ScheduleReminderScheduler.get(context) }
    val customRevision = settingsManager.revision
    val customCourses = remember(customRevision, routeAccountKey) { settingsManager.getCustomCourses(routeAccountKey) }
    val remindersRevision = reminderScheduler.revision
    val settingsTerm = settingsTermOverride ?: resolvedTermId
    val termTimeBase = remember(settingsTerm, remindersRevision) {
        reminderScheduler.timeBase(routeAccountKey, settingsTerm)
            ?: ScheduleDates.defaultTimeBase(settingsTerm)
    }
    val displayedTimeBase = remember(resolvedTermId, remindersRevision) {
        reminderScheduler.timeBase(routeAccountKey, resolvedTermId)
            ?: ScheduleDates.defaultTimeBase(resolvedTermId)
    }
    val termMaxWeek = remember(resolvedTermId) {
        ScheduleDates.defaultTermWeeks(resolvedTermId) ?: com.buct.course.schedule.ScheduleMaxWeeks
    }
    fun periodTimesFor(base: ScheduleTimeBase?): List<ScheduleSettingsManager.PeriodTime> = settingsManager.getPeriodTimes().map {
        it.copy(startTime = base?.periodStarts?.get(it.period) ?: it.startTime, endTime = base?.periodEnds?.get(it.period) ?: it.endTime)
    }
    val focusRegistry = remember { com.buct.course.ui.screen.ScheduleFocusRegistry() }
    val reminderRequest = CourseReminderNavigation.requestedId
    LaunchedEffect(reminderRequest) {
        if (reminderRequest != null) {
            detailSourceBounds = null
            reminderScheduler.findById(reminderRequest)?.let {
                notificationCourseJson = ReminderJson.reminder(it).toString()
                detailId = it.course.id
            }
            CourseReminderNavigation.consume()
        }
    }

    val snapshotForCache = ScheduleRouteSnapshot(
        savedAtMs = System.currentTimeMillis(),
        currentWeek = currentWeek,
        courses = courses,
        periodTimes = periodTimes,
        periodCount = periodCount,
        semesterIndex = semesterIndex,
        termId = resolvedTermId,
        selectedTermId = selectedTerm.id,
        appliedCalendar = appliedCalendar
    )
    val latestSnapshotForCache by rememberUpdatedState(snapshotForCache)
    val canCacheSnapshot by rememberUpdatedState(hasInitializedRoute && !isLoading && loadError.isBlank())
    DisposableEffect(routeAccountKey) {
        onDispose {
            if (canCacheSnapshot) {
                ScheduleRouteMemoryCache.put(routeAccountKey, latestSnapshotForCache)
            }
        }
    }
    
    // Colors
    val courseColors = remember {
        listOf(
            Color(0xFF5C6BC0), Color(0xFF42A5F5), Color(0xFF66BB6A), Color(0xFFFFA726),
            Color(0xFFAB47BC), Color(0xFFEF5350), Color(0xFF26C6DA), Color(0xFF8D6E63)
        )
    }

    fun displaySchedule(entries: List<com.buct.course.schedule.NetworkScheduleCourse>) = entries.map { entry ->
        val c = entry.course
        ScheduleCourseUi(c.name, c.teacher, c.location, c.day, c.startPeriod, c.endPeriod, c.weeks,
            courseColors[ScheduleIdentity.colorIndex(c.id, courseColors.size)], sourceId = entry.sourceId, id = c.id)
    }

    // 只在自己的响应确认仍有效时更新分享缓存，查看好友课表不能覆盖它。
    fun ownSchedule(json: String, term: String, parsed: List<com.buct.course.schedule.NetworkScheduleCourse> =
        requireNotNull(ScheduleJson.parse(json))): List<ScheduleCourseUi> {
        com.buct.course.social.ScheduleShareCache.update(routeAccountKey, term, json)
        return displaySchedule(parsed)
    }

    fun reloadCustomCourses(currentList: List<ScheduleCourseUi>) = mergeScheduleCourses(
        currentList, settingsManager.getCustomCourses(routeAccountKey),
        settingsManager.getCourseOverrides(routeAccountKey), courseColors
    )

    // ---- 朋友的课表：存在本机固定目录，切换账号面板里直接可选 ----
    val viewingFriendEntry = remember(viewingFriendId, showAccountSwitcher, routeAccountKey) {
        viewingFriendId?.let { com.buct.course.social.FriendScheduleStore.find(context, it) }
    }
    val friendCourses = remember(viewingFriendEntry) {
        viewingFriendEntry?.let { entry ->
            com.buct.course.social.FriendScheduleStore.readJson(entry)?.let { ScheduleJson.parse(it) }?.let { displaySchedule(it) }
        }.orEmpty()
    }
    val friendSchedulesForDialog = remember(showAccountSwitcher) {
        com.buct.course.social.FriendScheduleStore.list(context)
    }
    val displayCourses = if (viewingFriendEntry != null) friendCourses else courses
    val effectiveAccountLabel = viewingFriendEntry?.let { "${it.label}的课表" } ?: accountLabel

    // Load Schedule Function
    val loadSchedule = remember(selectedTerm.id, session.token) {
        fun(forceRefresh: Boolean) {
            if (isDemoMode) {
                resolvedTermId = selectedTerm.id
                courses = reloadCustomCourses(DemoData.scheduleCourses())
                isLoading = false
                return
            }
            val school = UserManager.getInstance().currentSchool
            if (school == null) return
            val ticket = requests.begin("schedule")
            studyLoadJob?.cancel()
            val account = UserManager.getInstance().currentAccountStorageKey
            val requestedTerm = selectedTerm
            val cached = scheduleCache.selectedTerm(account, school.id, requestedTerm)
            loadError = ""
            val onlineSync = com.buct.course.manager.SyncSettings.enabled(context)
            // 先切换学期上下文。没有缓存或读取失败时也不能借用上一学期的分享数据和空教室参数。
            if (resolvedTermId != requestedTerm.id) {
                resolvedTermId = requestedTerm.id
                com.buct.course.social.ScheduleShareCache.clear()
                courses = reloadCustomCourses(emptyList())
            }
            // 在线同步关闭：手动刷新 → 提示并仅展示本地数据，不联网
            if (forceRefresh && !onlineSync) {
                if (cached != null) {
                    courses = reloadCustomCourses(ownSchedule(cached.json, cached.term.id))
                    resolvedTermId = cached.term.id
                    reminderScheduler.updateSnapshot(routeAccountKey, cached.term.id, courses.map { it.record() })
                }
                isLoading = false
                com.buct.course.ui.system.GlassToaster.show("在线同步未开启，请到设置页打开「在线同步」后再刷新")
                return
            }
            if (!forceRefresh && cached != null) {
                courses = reloadCustomCourses(ownSchedule(cached.json, cached.term.id))
                resolvedTermId = cached.term.id
                isLoading = false
                reminderScheduler.updateSnapshot(routeAccountKey, cached.term.id, courses.map { it.record() })
                if (!onlineSync) return
            }
            // 在线同步关闭且无本地数据：不联网，提示开启
            if (!onlineSync && cached == null) {
                courses = reloadCustomCourses(emptyList())
                isLoading = false
                com.buct.course.ui.system.GlassToaster.show("暂无本地课表数据，请到设置页开启「在线同步」自动下载")
                return
            }
            val hasRetainedSchedule = cached != null || courses.isNotEmpty()
            isLoading = true

            studyLoadJob = scope.launch {
                try {
                    // 自动进入、手动同步和失败重试共享同一续期与请求生命周期。
                    com.buct.course.utils.SessionRepair.onPageEntry(context, ticket.session)
                    if (!requests.isCurrent(ticket) || !com.buct.course.manager.SyncSettings.enabled(context)) return@launch
                    val loaded = withContext(Dispatchers.IO) {
                        if (AcademicGatewayFactory.supports(school)) {
                            scheduleCache.loadTerm(account, school.id, requestedTerm, forceRefresh = true) {
                                AcademicStudyBridge.reader(school, account, ticket.session)
                            }
                        } else {
                            val json = academicSchedule(school, requestedTerm.id)
                            CachedSchedule(currentTerm, requestedTerm, json, false)
                        }
                    }
                    if (!requests.isCurrent(ticket)) return@launch
                    val parsed = withContext(Dispatchers.Default) { ScheduleJson.parse(loaded.json) }
                    if (!requests.isCurrent(ticket) || !com.buct.course.manager.SyncSettings.enabled(context)) return@launch
                    if (parsed == null) throw java.io.IOException("课表响应无效，请重试")
                    scheduleCache.save(account, school.id, loaded)
                    courses = reloadCustomCourses(ownSchedule(loaded.json, loaded.term.id, parsed))
                    resolvedTermId = loaded.term.id
                    reminderScheduler.updateSnapshot(routeAccountKey, loaded.term.id, courses.map { it.record() })
                    if (forceRefresh) GlassToaster.show("已同步课表")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!requests.isCurrent(ticket)) return@launch
                    val expired = e is SessionExpiredException ||
                        (e as? com.buct.course.academic.AcademicException)?.status ==
                            com.buct.course.academic.AcademicStatus.SESSION_EXPIRED
                    if (expired) CourseApiClient.getInstance().notifyCookieExpired(ticket.session)
                    val message = if (expired) "登录状态已失效，请重新登录" else "课表同步失败，请重试"
                    if (!hasRetainedSchedule) loadError = message
                    else if (forceRefresh) GlassToaster.show("同步失败，已保留本地课表")
                } finally {
                    if (requests.isCurrent(ticket)) isLoading = false
                }
            }
        }
    }

    // Init Effect
    LaunchedEffect(routeAccountKey) {
        if (restoredSnapshot == null) {
            periodCount = settingsManager.periodCount
            periodTimes = settingsManager.getPeriodTimes().map {
                PeriodTimeUi(it.period, it.startTime, it.endTime)
            }
        }
    }
    
    // 监听学期切换并重新加载
    LaunchedEffect(selectedTerm.id, session.token, com.buct.course.manager.SyncSettings.enabled(context)) {
        hasInitializedRoute = true
        loadSchedule(false)
    }

    // Refresh custom courses when dialogs close
    LaunchedEffect(customRevision, routeAccountKey) {
        courses = reloadCustomCourses(courses)
        periodCount = settingsManager.periodCount
    }
    LaunchedEffect(resolvedTermId) {
        if (resolvedTermId.isNotBlank() && selectedTerm == currentTerm) {
            val legacyDate = ScheduleTimeBase.dateFromMillis(settingsManager.semesterStartDate)
            // 单学期时代的旧开学日期只能迁移到它实际所属的学期，不能覆盖第二学期 / 小学期的校历日期。
            if (ScheduleDates.dateFallsInTerm(resolvedTermId, legacyDate)) {
                reminderScheduler.migrateLegacyTimeBase(routeAccountKey, resolvedTermId, ScheduleTimeBase(
                    legacyDate, periodTimes.associate { it.period to it.startTime },
                    periodTimes.associate { it.period to it.endTime }))
            }
        }
    }
    LaunchedEffect(displayedTimeBase) {
        periodTimes = periodTimesFor(displayedTimeBase).map { PeriodTimeUi(it.period, it.startTime, it.endTime) }
    }
    LaunchedEffect(resolvedTermId, displayedTimeBase?.firstWeekDate, termMaxWeek) {
        if (resolvedTermId.isBlank()) return@LaunchedEffect
        val calendar = "$resolvedTermId|${displayedTimeBase?.firstWeekDate.orEmpty()}"
        // Apply date changes when saved, including system-back dismissal. Retain a
        // browsed week across page restoration and unrelated reminder/time changes.
        if (appliedCalendar != calendar) {
            appliedCalendar = calendar
            currentWeek = ScheduleDates.weekAtClamped(displayedTimeBase?.firstWeekDate, System.currentTimeMillis(), termMaxWeek)
        }
    }
    LaunchedEffect(undoDeadline) {
        if (undoDeadline > 0) {
            kotlinx.coroutines.delay((undoDeadline - System.currentTimeMillis()).coerceAtLeast(0))
            deletedCourseJson = null
            deletedRemindersJson = "[]"
        }
    }
    com.buct.course.ui.system.ReportPageContent(courses.isNotEmpty())
    // 日视图所需的「今天」参考点
    val todayCalendar = remember { Calendar.getInstance() }
    val todayWeekday = remember { ((todayCalendar.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 }
    val todayWeekNumber = displayedTimeBase?.firstWeekDate?.let {
        com.buct.course.schedule.ScheduleDates.weekAtClamped(it, System.currentTimeMillis(), termMaxWeek)
    } ?: 1
    Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(com.buct.course.ui.screen.LocalScheduleFocus provides focusRegistry) {
    ScheduleScreen(
        currentWeek = currentWeek,
        courses = displayCourses,
        isLoading = if (viewingFriendEntry != null) false else isLoading,
        errorMessage = if (viewingFriendEntry != null) "" else loadError,
        onRetry = { loadSchedule(true) },
        periodTimes = periodTimes,
        periodCount = periodCount,
        firstWeekDate = displayedTimeBase?.firstWeekDate,
        weekRequestKey = appliedCalendar.orEmpty(),
        onWeekChange = { currentWeek = it },
        onCourseClick = {
            notificationCourseJson = null
            // Freeze the tapped card before pager neighbours or sheet layout update their bounds.
            detailSourceBounds = focusRegistry.bounds(it.id)
            detailId = it.id
        },
        onEmptyCellClick = { day, period -> emptyClassroomRequest = EmptyClassroomRequest(currentWeek, day, period) },
        onSettingsClick = { settingsTermOverride = null; showSettingsDialog = true },
        onExportClick = {
            if (displayCourses.isEmpty()) {
                GlassToaster.show("课表为空，无法导出")
            } else {
                try {
                    val semesterStart = ScheduleDates.firstMonday(displayedTimeBase?.firstWeekDate)
                    if (semesterStart == null) {
                        GlassToaster.show("请先设置这个学期的第一周周一日期")
                        settingsTermOverride = null
                        showSettingsDialog = true
                    } else {
                    ICalExporter.exportAndShare(
                        context = context,
                        courses = displayCourses,
                        semesterStartDate = semesterStart,
                        totalWeeks = ScheduleMaxWeeks,
                        periodTimes = periodTimes.associate { it.period to (it.startTime to it.endTime) }
                    )
                    GlassToaster.show("课表已导出，可导入到系统日历中查看")
                    }
                } catch (e: Exception) {
                    GlassToaster.show("导出失败：${e.message}")
                }
            }
        },
        semesterIndex = semesterIndex,
        onSelectSemester = { index ->
            selectedTermId = "${selectedTerm.year}-${selectedTerm.year + 1}-${index + 1}"
        },
        academicYear = selectedTerm.year,
        academicYears = academicYears,
        onSelectAcademicYear = { year ->
            selectedTermId = "${year}-${year + 1}-${selectedTerm.semester}"
        },
        dayView = dayView,
        onDayViewChange = { value ->
            dayView = value
            if (value) {
                // 切到日视图 = 看「今天」：定位今天所在周与星期，避免停在
                // 别的周而显示空白。
                selectedDay = todayWeekday
                currentWeek = todayWeekNumber.coerceIn(1, com.buct.course.schedule.ScheduleMaxWeeks)
            }
        },
        selectedDay = selectedDay,
        onDaySelect = { day ->
            dayView = true
            selectedDay = day
        },
        onTodayClick = {
            // 日视图点「今天」：回到今天（选中今天、跳本周）；
            // 周视图点「本周」：只跳回本周，保持整周视图。
            if (dayView) selectedDay = todayWeekday
            currentWeek = todayWeekNumber.coerceIn(1, com.buct.course.schedule.ScheduleMaxWeeks)
        },
        // 考试安排 = 成绩页共享缓存（教务）+ 本地自建考试
        exams = run {
            val localExamRevision = com.buct.course.manager.CustomExamStore.revision
            remember(localExamRevision, com.buct.course.ui.screen.ExamScheduleSharedCache.examList) {
                com.buct.course.ui.screen.mergeExamsWithLocal(
                    context,
                    com.buct.course.ui.screen.ExamScheduleSharedCache.examList
                )
            }
        },
        accountLabel = effectiveAccountLabel,
        onAccountClick = { showAccountSwitcher = true }
    )
    }
    if (showAccountSwitcher) {
        com.buct.course.ui.screen.AccountSwitcherDialog(
            accounts = savedAccounts,
            currentKey = UserManager.getInstance().currentAccountKey,
            onSelect = { switchAccount(it) },
            onManage = {
                showAccountSwitcher = false
                showSettingsDialog = true
            },
            onDismiss = { showAccountSwitcher = false },
            friendSchedules = friendSchedulesForDialog,
            currentFriendId = viewingFriendId,
            onSelectFriend = { id ->
                viewingFriendId = id
                showAccountSwitcher = false
                GlassToaster.show("已切换到朋友的课表（只读）")
            }
        )
    }
    emptyClassroomRequest?.let { request ->
        EmptyClassroomDialog(
            semester = selectedTerm.id,
            week = request.week,
            day = request.day,
            period = request.period,
            onDismiss = { emptyClassroomRequest = null }
        )
    }

    if (deletedCourseJson != null) {
        androidx.compose.material3.Snackbar(
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp)
                .padding(bottom = com.buct.course.ui.system.LocalAppOverlayBottomInset.current + 12.dp),
            action = {
                androidx.compose.material3.TextButton(onClick = {
                    if (System.currentTimeMillis() < undoDeadline) {
                        val record = deletedCourseJson?.let { ReminderJson.course(JSONObject(it)) }
                        if (record != null) {
                            settingsManager.updateCustomCourse(ScheduleSettingsManager.CustomCourse(record.id.removePrefix("custom:"), record.name,
                                record.location, record.teacher, record.day, record.startPeriod, record.endPeriod, record.weeks), routeAccountKey)
                            reminderScheduler.restoreUndo(deletedRemindersJson)
                        }
                    }
                    deletedCourseJson = null
                }) { Text("撤销") }
            }
        ) { Text("已删除课程") }
    }
    }
    
    if (showSettingsDialog) {
        com.buct.course.ui.system.GlassSubpage(onDismiss = { showSettingsDialog = false; settingsTermOverride = null }) { close ->
            ScheduleSettingsScreen(
                manager = settingsManager,
                periodTimesOverride = periodTimesFor(termTimeBase),
                semesterStartOverride = termTimeBase?.firstWeekDate?.takeIf { it.isNotBlank() }?.let {
                    runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).parse(it)?.time }.getOrNull()
                } ?: 0L,
                onSemesterStartChange = { millis ->
                    if (selectedTerm == currentTerm && settingsTermOverride == null) settingsManager.semesterStartDate = millis
                    val times = periodTimesFor(termTimeBase)
                    reminderScheduler.updateTimeBase(routeAccountKey, settingsTerm, ScheduleTimeBase(
                        ScheduleTimeBase.dateFromMillis(millis), times.associate { it.period to it.startTime }, times.associate { it.period to it.endTime }))
                },
                onPeriodTimesChange = { times ->
                    if (selectedTerm == currentTerm && settingsTermOverride == null) settingsManager.savePeriodTimes(times)
                    reminderScheduler.updateTimeBase(routeAccountKey, settingsTerm,
                        (reminderScheduler.timeBase(routeAccountKey, settingsTerm) ?: ScheduleTimeBase()).copy(
                            periodStarts = times.associate { it.period to it.startTime }, periodEnds = times.associate { it.period to it.endTime }))
                },
                customCourses = customCourses,
                onAddCustomCourse = { editingId = java.util.UUID.randomUUID().toString() },
                onEditCustomCourse = { editingId = it },
                onSyncSchedule = {
                    close()
                    loadSchedule(true)
                },
                onClose = {
                    periodCount = settingsManager.periodCount
                    periodTimes = periodTimesFor(displayedTimeBase).map { PeriodTimeUi(it.period, it.startTime, it.endTime) }
                    close()
                }
            )
        }
    }
    
    val notificationCourse = notificationCourseJson?.let { runCatching { ReminderJson.reminder(JSONObject(it)) }.getOrNull() }
    val detailTerm = notificationCourse?.key?.term ?: resolvedTermId
    val selectedDetail = if (viewingFriendEntry != null) {
        displayCourses.firstOrNull { it.id == detailId }
    } else {
        courses.firstOrNull { it.id == detailId && detailTerm == resolvedTermId }
    } ?: notificationCourse?.course?.let {
        ScheduleCourseUi(it.name, it.teacher, it.location, it.day, it.startPeriod, it.endPeriod, it.weeks,
            courseColors[ScheduleIdentity.colorIndex(it.id, courseColors.size)], it.custom, if (it.custom) it.id.removePrefix("custom:") else "", id = it.id)
    }
    selectedDetail?.let { course ->
        com.buct.course.ui.screen.ScheduleCourseSheet(course, routeAccountKey, detailTerm, if (detailTerm == resolvedTermId) courses else listOf(course),
            sourceCenterX = detailSourceBounds?.center?.x,
            sourceBounds = detailSourceBounds,
            onDismiss = { detailId = null; detailSourceBounds = null; notificationCourseJson = null; focusRegistry.restore(course.id) },
            onEdit = { if (course.isCustom) editingId = course.customId else editingOverrideId = course.id },
            onConfigureTime = { settingsTermOverride = detailTerm; showSettingsDialog = true },
            onDelete = {
                deletedCourseJson = ReminderJson.course(course.record()).toString()
                deletedRemindersJson = reminderScheduler.encodeUndo(reminderScheduler.removeCourse(routeAccountKey, course.id))
                undoDeadline = System.currentTimeMillis() + 5000L
                settingsManager.removeCustomCourse(course.customId, routeAccountKey)
                detailId = null
                detailSourceBounds = null
                notificationCourseJson = null
                focusRegistry.restore(course.id)
            })
    }
    editingId?.let { id ->
        val initial = customCourses.firstOrNull { it.id == id } ?: ScheduleSettingsManager.CustomCourse(
            id, "", "", "", 1, 1, 2, "1-16周")
        com.buct.course.ui.system.GlassSubpage(onDismiss = { editingId = null }) { close ->
            com.buct.course.ui.screen.ScheduleCourseEditor(initial, courses, periodCount,
                isNew = customCourses.none { it.id == id }, onClose = close, onSave = { saved ->
                    settingsManager.updateCustomCourse(saved, routeAccountKey)
                    reminderScheduler.updateCustomCourse(routeAccountKey, ScheduleCourseRecord("custom:${saved.id}", saved.name,
                        saved.teacher, saved.location, saved.day, saved.startPeriod, saved.endPeriod, saved.weeks, true))
                    notificationCourse?.key?.storageId?.let { reminderScheduler.findById(it) }?.let {
                        notificationCourseJson = ReminderJson.reminder(it).toString()
                    }
                    close()
                })
        }
    }
    editingOverrideId?.let { id ->
        val base = courses.firstOrNull { it.id == id && !it.isCustom }
        if (base != null) {
            val initial = ScheduleSettingsManager.CustomCourse(
                id = base.id,
                name = base.name,
                location = base.location,
                teacher = base.teacher,
                day = base.day,
                startPeriod = base.startPeriod,
                endPeriod = base.endPeriod,
                weeks = base.weeks
            )
            com.buct.course.ui.system.GlassSubpage(onDismiss = { editingOverrideId = null }) { close ->
                com.buct.course.ui.screen.ScheduleCourseEditor(initial, courses, periodCount,
                    isNew = false, onClose = close, onSave = { saved ->
                        settingsManager.updateCourseOverride(
                            ScheduleSettingsManager.CourseOverride(
                                courseId = base.id,
                                name = saved.name,
                                location = saved.location,
                                teacher = saved.teacher,
                                day = saved.day,
                                startPeriod = saved.startPeriod,
                                endPeriod = saved.endPeriod,
                                weeks = saved.weeks
                            ),
                            routeAccountKey
                        )
                        reminderScheduler.updateCustomCourse(routeAccountKey, ScheduleCourseRecord(base.id, saved.name,
                            saved.teacher, saved.location, saved.day, saved.startPeriod, saved.endPeriod, saved.weeks, false))
                        close()
                    })
            }
        } else {
            editingOverrideId = null
        }
    }
}
