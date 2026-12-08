package com.buct.course.ui.screen

import com.buct.course.ui.theme.moduleEntrance
import com.buct.course.ui.theme.ModuleMotion

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.ui.system.GlassSegmentedBar
import com.buct.course.ui.system.GlassTextField
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.SystemSectionHeader
import com.buct.course.ui.system.SystemStatStrip
import com.buct.course.ui.system.SystemStatusBadge
import com.buct.course.ui.system.SystemTone
import com.buct.course.model.CustomExam
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.buct.course.ui.system.LocalAppBackdrop
import com.buct.course.ui.system.LocalAppOverlayBottomInset
import com.buct.course.ui.system.SystemDivider
import com.buct.course.ui.system.SystemPicker
import com.buct.course.ui.system.isBackdropSupported
import com.buct.course.ui.system.rememberGlassAccessibilityMode
import com.buct.course.ui.system.reportNoticeAnchor
import com.buct.course.ui.theme.NeuPrimary
import com.buct.course.ui.theme.SemanticDanger
import com.buct.course.ui.theme.SemanticInfo
import com.buct.course.ui.theme.SemanticSuccess
import com.buct.course.ui.theme.SemanticWarning
import kotlinx.coroutines.launch

data class GradeItemUi(
    val courseName: String,
    val grade: String,
    val credits: String,
    val gpa: String,
    val courseType: String,
    val year: String = "",
    val term: String = "",
    val college: String = "",
    val courseCode: String = "",
    val teachingClass: String = "",
    val jxbId: String = "",
    val jobId: String = "",
    val detail: String = ""
)

data class ExamItemUi(
    val courseName: String,
    val examTime: String,
    val location: String,
    val seatNumber: String,
    val examName: String,
    val teacher: String,
    /** 自建考试才有 id；教务同步来的为空。 */
    val id: String = "",
    /** true = 用户自己添加的考试，或教务考试的本地覆盖。 */
    val isCustom: Boolean = false,
    /** 自建考试的开始时间戳，用于排序与「已结束」判断。 */
    val startAt: Long = 0L,
    /**
     * 教务考试的稳定匹配键；非空且 isCustom=false 表示原样来自教务，
     * 非空且 isCustom=true 表示这是用户对本机教务考试的覆盖。
     */
    val remoteKey: String = ""
)

/** 教务考试的稳定匹配键：课程 + 考试类型；类型为空时退回考试时间。 */
fun remoteExamKey(courseName: String, examName: String, examTime: String): String =
    courseName.trim() + "|" + examName.trim().ifBlank { examTime.trim() }

/** 是否已经考完：考试当天仍显示，第二天起算结束。 */
private fun ExamItemUi.isPastExam(): Boolean {
    val millis = com.buct.course.schedule.ScheduleDates.parseDateMillis(examTime) ?: return false
    return millis + 24 * 60 * 60 * 1000L < System.currentTimeMillis()
}

/**
 * 考试类型标签归一化。
 *
 * 教务返回的「考试名称」格式不统一：有的是「考试」，有的是
 * 「期末考试（学期中考试周）」——括号里还带「学期中」，会让「期中」判断误命中，
 * 而且长标签会把课程名挤成省略号。这里先去掉括号补充说明，再压成 2–4 个字。
 */
fun examBadgeLabel(raw: String, examWeek: Int? = null): String {
    val core = raw.trim().substringBefore("（").substringBefore("(").trim()
    if (core.isEmpty()) return "考试"
    return when {
        core.contains("补考") -> "补考"
        core.contains("重修") -> "重修"
        core.contains("缓考") -> "缓考"
        // 教务偶尔把学期末的期末考试写成「期中考试（学期中考试周）」——
        // 但时间落在第 18 周及以后的其实就是期末，按考试时间纠正
        examWeek != null && examWeek >= 18 && core.contains("期中") -> "期末"
        core.contains("期末") -> "期末"
        core.contains("期中") -> "期中"
        else -> if (core.length <= 4) core else "考试"
    }
}

fun examBadgeTone(raw: String, examWeek: Int? = null): SystemTone = when (examBadgeLabel(raw, examWeek)) {
    "期中", "补考", "重修", "缓考" -> SystemTone.Warning
    else -> SystemTone.Info
}

/**
 * 把本地自建考试并入教务考试列表。
 * 时间格式刻意与教务保持一致（yyyy-MM-dd(HH:mm-HH:mm)），
 * 这样周次换算、日视图、小组件都能直接复用现成逻辑。
 */
fun mergeExamsWithLocal(
    context: android.content.Context,
    remote: List<ExamItemUi>
): List<ExamItemUi> {
    val allLocal = com.buct.course.manager.CustomExamStore.list(context).filterNot { it.hidden }
    // remoteKey 非空的是“教务考试本地覆盖”，不直接追加，而是替换对应的教务条目。
    val overrides = allLocal.filter { it.remoteKey.isNotBlank() }.associateBy { it.remoteKey }
    val custom = allLocal.filter { it.remoteKey.isBlank() }
    val startFormat = java.text.SimpleDateFormat("yyyy-MM-dd(HH:mm", java.util.Locale.CHINA)
    val endFormat = java.text.SimpleDateFormat("HH:mm)", java.util.Locale.CHINA)

    fun CustomExam.toUi(remoteKey: String, teacher: String = ""): ExamItemUi {
        val end = if (endAt > startAt) endAt else startAt + 2 * 60 * 60 * 1000L
        return ExamItemUi(
            courseName = course.ifBlank { title },
            examTime = startFormat.format(java.util.Date(startAt)) + "-" + endFormat.format(java.util.Date(end)),
            location = location,
            seatNumber = seat,
            examName = title,
            teacher = teacher,
            id = id,
            isCustom = true,
            startAt = startAt,
            remoteKey = remoteKey
        )
    }

    val mergedRemote = remote.map { item ->
        val key = item.remoteKey.ifBlank {
            remoteExamKey(item.courseName, item.examName, item.examTime)
        }
        val override = overrides[key]
        if (override != null) {
            // 保留教务返回的教师信息；其余字段用本地覆盖。
            override.toUi(remoteKey = key, teacher = item.teacher)
        } else {
            item.copy(remoteKey = key)
        }
    }
    val mappedCustom = custom.map { it.toUi(remoteKey = "") }
    return (mergedRemote + mappedCustom).sortedBy { item ->
        com.buct.course.schedule.ScheduleDates.parseDateMillis(item.examTime) ?: Long.MAX_VALUE
    }
}

/**
 * 考试安排跨路由共享缓存：成绩页（GradesRoute）加载后写入，
 * 课表页（ScheduleRoute）读取以在日视图/周视图展示当天/本周考试。
 */object ExamScheduleSharedCache {
    @Volatile var examList: List<ExamItemUi> = emptyList()
    @Volatile var examSemester: String = ""
    @Volatile var updatedAt: Long = 0L
}

/**
 * 北化教务处官方 GPA 规则（https://jiaowuchu.buct.edu.cn/2024/0322/c614a189338/page.htm）：
 * 素质教育课程、两级制计分课程、体育课程不参与平均学分绩点（GPA）的计算，其他课程都要计入。
 */
internal fun isGpaExcludedGrade(grade: GradeItemUi): Boolean {
    // 1. 素质教育课程（课程性质含"素质教育"，如"素质教育课程选修"）
    if (grade.courseType.contains("素质教育")) return true
    // 2. 体育课程（课程代码 PHE 开头，或课程名含"体育"）
    if (grade.courseCode.startsWith("PHE", ignoreCase = true)) return true
    if (grade.courseName.contains("体育")) return true
    // 3. 两级制计分课程（成绩只记 合格/不合格/P/U/Pass，无绩点）
    return isTwoLevelGrade(grade.grade)
}

/** 两级制成绩：只记合格/不合格，取得学分但不计入 GPA。 */
internal fun isTwoLevelGrade(raw: String): Boolean {
    val g = raw.trim()
    return g == "合格" || g == "不合格" ||
        g.equals("P", ignoreCase = true) || g.equals("U", ignoreCase = true) ||
        g.equals("Pass", ignoreCase = true) || g.equals("Unpass", ignoreCase = true) ||
        g.equals("通过", ignoreCase = true) || g.equals("不通过", ignoreCase = true) ||
        g.equals("未通过", ignoreCase = true)
}

/**
 * 北化官方 4.33 制课程绩点换算。
 * 百分制、字母制都计入 GPA；F/不及格按 0.00 计入；两级制返回 null（不计入）。
 * 学校接口通常会直接给 gradePoint，这里作为缺失/异常时的兜底。
 */
internal fun gradePointFor(raw: String): Double? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (isTwoLevelGrade(text)) return null
    val upper = text.uppercase()
    when (upper) {
        "A+" -> return 4.33
        "A" -> return 4.00
        "A-" -> return 3.67
        "B+" -> return 3.33
        "B" -> return 3.00
        "B-" -> return 2.67
        "C+" -> return 2.33
        "C" -> return 2.00
        "C-" -> return 1.67
        "D+" -> return 1.33
        "D" -> return 1.00
        "F" -> return 0.0
    }
    when (text) {
        "优秀", "优" -> return 4.33
        "良好", "良" -> return 3.33
        "中等", "中" -> return 2.33
        "及格" -> return 1.33
        "不及格" -> return 0.0
    }
    val score = text.toDoubleOrNull() ?: return null
    if (score < 0.0 || score > 100.0) return null
    return when {
        score >= 95 -> 4.33
        score >= 90 -> 4.00
        score >= 85 -> 3.67
        score >= 82 -> 3.33
        score >= 78 -> 3.00
        score >= 75 -> 2.67
        score >= 72 -> 2.33
        score >= 68 -> 2.00
        score >= 64 -> 1.67
        score >= 61 -> 1.33
        score >= 60 -> 1.00
        else -> 0.0
    }
}

/** 优先使用学校返回的绩点；缺失或超出 4.33 制范围时按成绩换算。 */
internal fun effectiveGradePoint(grade: GradeItemUi): Double? {
    val fromApi = grade.gpa.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..4.33 }
    return fromApi ?: gradePointFor(grade.grade)
}

internal fun semesterAverageGpa(grades: List<GradeItemUi>): String {
    // 按北化官方规则：素质教育课程、两级制计分课程、体育课程不参与 GPA
    val graded = grades.filterNot { isGpaExcludedGrade(it) }.mapNotNull { grade ->
        val credit = grade.credits.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return@mapNotNull null
        val point = effectiveGradePoint(grade) ?: return@mapNotNull null
        credit to point
    }
    val credits = graded.sumOf { it.first }
    return if (credits > 0) java.lang.String.format(java.util.Locale.ROOT, "%.2f", graded.sumOf { it.first * it.second } / credits) else "--"
}

data class OverallStatsUi(
    val gpa: String,
    val credits: String,
    val courseCount: Int,
    val excellent: Int,
    val good: Int,
    val medium: Int,
    val pass: Int,
    val notGraded: Int = 0
)

// ── 顶栏折叠几何 ────────────────────────────────────────────────
// 与课表页同一条铁律：展开态与折叠态的高度【差】必须等于折叠行程，
// 于是顶栏收缩与内容上滚 1:1 对消、全程跟手。脱钩就会互相追赶。
//
// 总高不再写死：标题块要跟着系统字体缩放走，三个高度全部由下面这组 token 推导，
// 那条恒等式因此是结构性的（见 GradesHeaderMetrics.travel），不靠人肉对账。

private class GradesHeaderMetrics {
    var expanded by mutableStateOf(140.dp)
    var collapsed by mutableStateOf(68.dp)
    val travel: Dp get() = (expanded - collapsed).coerceAtLeast(1.dp)
}

@Composable
private fun rememberGradesHeaderMetrics(): GradesHeaderMetrics = remember(LocalDensity.current) { GradesHeaderMetrics() }

@Composable
fun GradesScreen(
    currentTab: Int,
    onTabChange: (Int) -> Unit,
    semesterGrades: List<GradeItemUi>,
    semesters: List<String>,
    currentSemester: String,
    onSemesterChange: (String) -> Unit,
    semesterIsLoading: Boolean,
    overallGrades: List<GradeItemUi>,
    overallStats: OverallStatsUi,
    overallIsLoading: Boolean,
    officialOverallGpa: String = "",
    examList: List<ExamItemUi>,
    examSemesters: List<String>,
    currentExamSemester: String,
    onExamSemesterChange: (String) -> Unit,
    examIsLoading: Boolean,
    onRefresh: () -> Unit,
    onAddExam: (() -> Unit)? = null,
    onEditExam: ((ExamItemUi) -> Unit)? = null,
    onExportGrades: (List<GradeItemUi>) -> Unit = {},
    semesterError: String = "",
    overallError: String = "",
    examError: String = ""
) {
    val tabTitles = listOf("学期", "总体", "考试")
    val isRefreshing = semesterIsLoading || overallIsLoading || examIsLoading
    val subtitle = when (currentTab) {
        0 -> "${semesterGrades.size} 门课程"
        1 -> "累计成绩与分布概览"
        else -> "近期考试安排"
    }

    // 每个 tab 一份滚动位置：共用一份会让切 tab 时另一页的位置被顶掉，
    // 折叠进度也跟着跳。顶栏读当前 tab 那一份。
    val semesterListState = rememberLazyListState()
    val overallListState = rememberLazyListState()
    val examListState = rememberLazyListState()
    val activeListState = when (currentTab) {
        0 -> semesterListState
        1 -> overallListState
        else -> examListState
    }
    val metrics = rememberGradesHeaderMetrics()
    val travelPx = with(LocalDensity.current) { metrics.travel.toPx() }
    val headerCollapse by remember(travelPx, activeListState) {
        derivedStateOf {
            // 第 0 项就是首屏那一块内容，它比行程高得多，所以只看它的偏移；
            // 一旦滚过第 0 项，直接判定为完全折叠。
            if (activeListState.firstVisibleItemIndex > 0) {
                1f
            } else {
                (activeListState.firstVisibleItemScrollOffset / travelPx).coerceIn(0f, 1f)
            }
        }
    }

    // 内容的捕获层。顶栏玻璃采样「壁纸 + 这一层」，于是列表从玻璃条底下穿过时
    // 会被折射；顶栏本身不在这一层内，不构成自采样。
    val wallpaperBackdrop = LocalAppBackdrop.current
    val contentBackdrop = if (wallpaperBackdrop != null && isBackdropSupported()) {
        rememberLayerBackdrop()
    } else {
        null
    }
    val headerSampleBackdrop = if (wallpaperBackdrop != null && contentBackdrop != null) {
        rememberCombinedBackdrop(wallpaperBackdrop, contentBackdrop)
    } else {
        null
    }

    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // 【常量】top inset：Scaffold 的 topPadding 随顶栏一起缩，喂给滚动容器会让
    // 内容走两倍行程（课表页踩过）。这里固定按展开态高度留白。
    val contentTopInset = statusBarHeight + metrics.expanded
    val contentBottomInset = LocalAppOverlayBottomInset.current + 24.dp

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            // topBar slot 只测量单个子项，内联通知必须与顶栏在同一个 Column 里
            Column(modifier = Modifier.moduleEntrance(0).reportNoticeAnchor()) {
                GradesHeader(
                    subtitle = subtitle,
                    tabTitles = tabTitles,
                    currentTab = currentTab,
                    onTabChange = onTabChange,
                    collapseFraction = headerCollapse,
                    metrics = metrics,
                    sampleBackdrop = headerSampleBackdrop,
                    shareEnabled = when (currentTab) {
                        0 -> semesterGrades.isNotEmpty()
                        1 -> overallGrades.isNotEmpty()
                        else -> false
                    },
                    showShare = currentTab != 2,
                    isRefreshing = isRefreshing,
                    onShare = {
                        val grades = if (currentTab == 0) semesterGrades else overallGrades
                        if (grades.isNotEmpty()) onExportGrades(grades)
                    },
                    onRefresh = onRefresh
                )
            }
        }
    ) { padding ->
        // 内容铺满整屏、从顶栏底下穿过；留白由各自的 contentPadding 负责（见上）。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(padding)
                .then(
                    if (contentBackdrop != null) {
                        Modifier.layerBackdrop(contentBackdrop)
                    } else {
                        Modifier
                    }
                )
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "grades_tab_content"
            ) { tab ->
                when (tab) {
                    0 -> SemesterGradesContent(
                        grades = semesterGrades,
                        semesters = semesters,
                        currentSemester = currentSemester,
                        onSemesterChange = onSemesterChange,
                        isLoading = semesterIsLoading,
                        error = semesterError,
                        listState = semesterListState,
                        officialOverallGpa = officialOverallGpa,
                        exams = examList,
                        topInset = contentTopInset,
                        bottomInset = contentBottomInset
                    )

                    1 -> OverallGradesContent(
                        grades = overallGrades,
                        stats = overallStats,
                        isLoading = overallIsLoading,
                        error = overallError,
                        listState = overallListState,
                        exams = examList,
                        topInset = contentTopInset,
                        bottomInset = contentBottomInset
                    )

                    else -> ExamScheduleContent(
                        exams = examList,
                        semesters = examSemesters,
                        currentSemester = currentExamSemester,
                        onSemesterChange = onExamSemesterChange,
                        isLoading = examIsLoading,
                        error = examError,
                        listState = examListState,
                        topInset = contentTopInset,
                        bottomInset = contentBottomInset,
                        onAddExam = onAddExam,
                        onEditExam = onEditExam
                    )
                }
            }
        }
    }
}

/**
 * 成绩页顶栏：上划收拢成一条悬浮玻璃胶囊。
 *
 * 展开态是 iOS 的大标题（直接浮在内容上）+ 一条**全宽原尺寸**的选择栏；折叠态只留选择栏。
 * 三个标签本身就说明了在哪一页，小标题是多余信息。
 *
 * 两枚动作钮**不属于任何一行**——它们是这个 Box 的第二个子节点，钉在右上角。理由有两条：
 * 1. 放进选择栏那一行就要和它抢宽度，三段中文标签会被挤成一条窄带；
 * 2. 标题块整块收掉之后，"标题行右上角"与"选择栏右侧"这两个位置的 y 几乎重合，
 *    所以芯片全程只走几 dp——真正在动的是选择栏升上来、以及它右侧连续让出的那一段。
 */
@Composable
private fun GradesHeader(
    subtitle: String, tabTitles: List<String>, currentTab: Int, onTabChange: (Int) -> Unit,
    collapseFraction: Float, metrics: GradesHeaderMetrics, sampleBackdrop: Backdrop?,
    showShare: Boolean, shareEnabled: Boolean, isRefreshing: Boolean,
    onShare: () -> Unit, onRefresh: () -> Unit
) {
    MeasuredGradesHeader(subtitle, tabTitles, currentTab, onTabChange, collapseFraction, sampleBackdrop,
        showShare, shareEnabled, isRefreshing, onShare, onRefresh) { expanded, collapsed ->
        metrics.expanded = expanded
        metrics.collapsed = collapsed
    }
}
@Composable
private fun OverallGradesContent(
    grades: List<GradeItemUi>,
    stats: OverallStatsUi,
    isLoading: Boolean,
    error: String,
    listState: LazyListState,
    exams: List<ExamItemUi>,
    topInset: Dp,
    bottomInset: Dp
) {
    val rowKeys = remember(grades) { gradeRowKeys(grades) }
    when {
        isLoading && grades.isEmpty() -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(top = topInset),
                contentAlignment = Alignment.Center
            ) {
                SystemLoadingState(text = "正在加载总体成绩…")
            }
        }

        grades.isEmpty() -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(top = topInset),
                contentAlignment = Alignment.Center
            ) {
                SystemEmptyState(
                    title = if (error.isNotBlank()) "总体成绩加载失败" else "暂无总体成绩",
                    message = error.ifBlank { "点击刷新获取最新成绩" }
                )
            }
        }

        else -> {
            LazyColumn(
                modifier = Modifier.fillMaxSize().imePadding(),
                state = listState,
                contentPadding = PaddingValues(
                    start = PagePadding,
                    end = PagePadding,
                    top = topInset,
                    bottom = bottomInset
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Column(Modifier.moduleEntrance(1), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        GradeRefreshStatus(isLoading, error)
                        SystemStatStrip(
                            items = listOf(
                                "累计绩点" to stats.gpa.ifBlank { "--" },
                                "已修学分" to stats.credits.ifBlank { "0" },
                                "总课程" to stats.courseCount.toString()
                            )
                        )
                        GradeDistributionCard(stats = stats)
                    }
                }

                // 单独成 item：键盘弹出时 BringIntoView 才能把整张测算卡滚到输入法上方
                item {
                    GpaGoalEstimatorCard(stats = stats)
                }

                item {
                    SystemSectionHeader(
                        title = "课程明细",
                        subtitle = "共 ${grades.size} 门课程"
                    )
                }

                items(grades.size, key = { rowKeys[it] }, contentType = { "grade" }) { index ->
                    GradeItemRow(item = grades[index], exams = exams)
                }
            }
        }
    }
}

@Composable
private fun SemesterGradesContent(
    grades: List<GradeItemUi>,
    semesters: List<String>,
    currentSemester: String,
    onSemesterChange: (String) -> Unit,
    isLoading: Boolean,
    error: String,
    listState: LazyListState,
    officialOverallGpa: String,
    exams: List<ExamItemUi>,
    topInset: Dp,
    bottomInset: Dp
) {
    val totalCredits = remember(grades) { grades.filterNot { isGpaExcludedGrade(it) }.sumOf { it.credits.toDoubleOrNull() ?: 0.0 } }
    val averageGpa = remember(grades, currentSemester, officialOverallGpa) {
        // 学期「全部」直接展示官方绩点（N105515 GPA），避免合并接口绩点字段口径差异
        if (currentSemester == "全部" && officialOverallGpa.isNotBlank()
            && officialOverallGpa != "0" && officialOverallGpa != "0.0") {
            officialOverallGpa
        } else {
            semesterAverageGpa(grades)
        }
    }
    val rowKeys = remember(grades) { gradeRowKeys(grades) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(
            start = PagePadding,
            end = PagePadding,
            top = topInset,
            bottom = bottomInset
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(Modifier.moduleEntrance(1), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SemesterSelector(
                    semesters = semesters,
                    currentSemester = currentSemester,
                    onSemesterChange = onSemesterChange
                )

                when {
                    isLoading && grades.isEmpty() -> SystemLoadingState(text = "正在加载学期成绩…")
                    error.isNotBlank() && grades.isEmpty() -> SystemEmptyState(title = "学期成绩加载失败", message = error)
                    grades.isEmpty() -> SystemEmptyState(
                        title = "暂无学期成绩",
                        message = if (currentSemester.isBlank()) {
                            "请选择学期查看成绩"
                        } else {
                            "$currentSemester 暂无成绩记录"
                        }
                    )
                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            GradeRefreshStatus(isLoading, error)
                            SystemStatStrip(
                                items = listOf(
                                    "平均绩点" to averageGpa,
                                    "总学分" to String.format("%.1f", totalCredits),
                                    "课程数" to grades.size.toString()
                                )
                            )
                            SystemSectionHeader(
                                title = "课程明细",
                                subtitle = null
                            )
                        }
                    }
                }
            }
        }

        if (grades.isNotEmpty()) {
            items(grades.size, key = { rowKeys[it] }, contentType = { "grade" }) { index ->
                GradeItemRow(item = grades[index], exams = exams)
            }
        }
    }
}

@Composable
private fun GradeRefreshStatus(isLoading: Boolean, error: String) {
    if (isLoading) {
        androidx.compose.material3.LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(2.dp)
        )
    } else if (error.isNotBlank()) {
        Text(error, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SemesterSelector(
    semesters: List<String>,
    currentSemester: String,
    onSemesterChange: (String) -> Unit
) {
    val selectedIndex = semesters.indexOf(currentSemester).takeIf { it >= 0 }
    SystemPicker(
        options = semesters,
        selectedIndex = selectedIndex,
        onSelect = { index -> onSemesterChange(semesters[index]) },
        modifier = Modifier.fillMaxWidth(),
        label = "学期",
        placeholder = "选择学期"
    )
}

@Composable
private fun GradeDistributionCard(
    stats: OverallStatsUi
) {
    SystemCard(
        modifier = Modifier.fillMaxWidth(),
        backgroundColor = MaterialTheme.colorScheme.surface,
        borderColor = MaterialTheme.colorScheme.outlineVariant
    ) {
        SystemSectionHeader(
            title = "成绩分布",
            subtitle = "按已统计课程划分"
        )

        GlassSegmentedBar(
            segments = listOf(
                stats.excellent.toFloat() to SemanticSuccess,
                stats.good.toFloat() to SemanticInfo,
                stats.medium.toFloat() to SemanticWarning,
                stats.pass.toFloat() to SemanticDanger
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DistributionItem("优", stats.excellent, SystemTone.Success, Modifier.weight(1f))
            DistributionItem("良", stats.good, SystemTone.Info, Modifier.weight(1f))
            DistributionItem("中", stats.medium, SystemTone.Warning, Modifier.weight(1f))
            DistributionItem("及", stats.pass, SystemTone.Danger, Modifier.weight(1f))
            if (stats.notGraded > 0) DistributionItem("未出分", stats.notGraded, SystemTone.Neutral, Modifier.weight(1f))
        }
    }
}

@Composable
private fun GpaGoalEstimatorCard(
    stats: OverallStatsUi
) {
    var remainingCreditsText by rememberSaveable { mutableStateOf("") }
    var targetGpaText by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val cardRequester = remember { BringIntoViewRequester() }
    var editorFocused by remember { mutableStateOf(false) }
    // 输入法弹出后再请求一次，避免 focus 时键盘还没完成展开，卡片仍被压在键盘下
    val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    LaunchedEffect(editorFocused, imeBottom) {
        if (editorFocused && imeBottom > 0.dp) {
            cardRequester.bringIntoView()
        }
    }
    val currentGpa = stats.gpa.toDoubleOrNull()
    val currentCredits = stats.credits.toDoubleOrNull()
    val remainingCredits = remainingCreditsText.toDoubleOrNull()
    val targetGpa = targetGpaText.toDoubleOrNull()
    val maxGpa = 4.33
    val ready = currentGpa != null && currentCredits != null && currentCredits > 0 &&
        remainingCredits != null && remainingCredits > 0 && targetGpa != null && targetGpa > 0
    val needed = if (ready) {
        (targetGpa!! * (currentCredits!! + remainingCredits!!) - currentGpa!! * currentCredits) / remainingCredits
    } else null
    val maxTarget = if (currentGpa != null && currentCredits != null && currentCredits > 0 &&
        remainingCredits != null && remainingCredits > 0
    ) {
        (currentGpa * currentCredits + maxGpa * remainingCredits) / (currentCredits + remainingCredits)
    } else null
    val need = needed
    val resultMode = when {
        need == null -> 0
        need > maxGpa -> 1
        need <= 0.0 -> 2
        else -> 3
    }
    // 结果行出现/切换分支会改变卡片高度，再滚一次保证结果不被键盘挡住
    LaunchedEffect(resultMode, editorFocused, imeBottom) {
        if (editorFocused && imeBottom > 0.dp && resultMode != 0) {
            cardRequester.bringIntoView()
        }
    }

    SystemCard(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(cardRequester),
        backgroundColor = MaterialTheme.colorScheme.surface,
        borderColor = MaterialTheme.colorScheme.outlineVariant
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "目标绩点测算",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "按剩余学分估算还需要多高的平均绩点",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                SystemStatusBadge(text = "4.33 制", tone = SystemTone.Info)
            }

            Text(
                text = "当前累计 ${stats.gpa.ifBlank { "--" }}，已修 ${stats.credits.ifBlank { "--" }} 学分（仅统计参与 GPA 的课程）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "北化 4.33 制：百分制、字母制计入 GPA；素质教育、体育、两级制（合格/不合格）不计入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "剩余学分",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    GlassTextField(
                        value = remainingCreditsText,
                        onValueChange = { remainingCreditsText = it.filter { ch -> ch.isDigit() || ch == '.' }.take(6) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                editorFocused = state.isFocused
                                if (state.isFocused) scope.launch { cardRequester.bringIntoView() }
                            },
                        placeholder = "如 60",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        minHeight = 48.dp
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "目标累计绩点",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    GlassTextField(
                        value = targetGpaText,
                        onValueChange = { targetGpaText = it.filter { ch -> ch.isDigit() || ch == '.' }.take(4) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                editorFocused = state.isFocused
                                if (state.isFocused) scope.launch { cardRequester.bringIntoView() }
                            },
                        placeholder = "如 3.2",
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        minHeight = 48.dp
                    )
                }
            }

            when {
                need == null -> Text(
                    text = "填入剩余学分和目标绩点后自动计算",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                need > maxGpa -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "按 4.33 制无法达到",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "剩余 $remainingCredits 学分全部满绩，累计最高约 ${String.format(java.util.Locale.ROOT, "%.2f", maxTarget ?: maxGpa)}；可降低目标或增加剩余学分。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                need <= 0.0 -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "当前累计已高于目标",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SemanticSuccess
                    )
                    Text(
                        text = "剩余课程即使绩点很低，累计也不容易被拉到目标以下；保持及格即可。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                else -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Text(
                        text = String.format(java.util.Locale.ROOT, "%.2f", need),
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "剩余课程平均绩点需达到",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "目标 ${String.format(java.util.Locale.ROOT, "%.2f", targetGpa ?: 0.0)} · 剩余 ${String.format(java.util.Locale.ROOT, "%.1f", remainingCredits ?: 0.0)} 学分",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DistributionItem(
    label: String,
    count: Int,
    tone: SystemTone,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SystemStatusBadge(
            text = label,
            tone = tone
        )
        Text(
            text = "$count 门",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GradeItemRow(
    item: GradeItemUi,
    exams: List<ExamItemUi>
) {
    val components = remember(item.detail) { parseGradeComponents(item.detail) }
    // 参考官网最新版：有成绩构成分项时默认展开直接展示（老师给的具体分和占比），无分项时收起
    var expanded by rememberSaveable(item.year, item.term, item.courseCode, item.courseName, item.jxbId) { mutableStateOf(components.isNotEmpty()) }
    val notes = remember(item.detail) {
        item.detail.split(Regex("\\s*[|；;]\\s*")).filter { it.isNotBlank() && parseGradeComponents(it).isEmpty() }
    }
    val gradeColor = getGradeColor(item.grade)
    val reduced = com.buct.course.ui.system.rememberGlassAccessibilityMode().reduceMotion
    val hasDetail = item.detail.isNotEmpty() || item.courseCode.isNotEmpty()
    val notGraded = item.grade.isBlank() || item.grade == "--" || item.grade == "null"
    val semesterLabel = remember(item.year, item.term) { formatSemesterLabel(item.year, item.term) }
    val exam = remember(item.courseName, exams) { exams.firstOrNull { it.courseName == item.courseName } }
    SystemCard(
        modifier = Modifier.fillMaxWidth().moduleEntrance(2),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        onClick = if (hasDetail) ({ expanded = !expanded }) else null
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                // 左侧：课程名 + 代码/学院
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.courseName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val subInfo = buildString {
                        if (item.courseCode.isNotEmpty()) append(item.courseCode)
                        if (item.college.isNotEmpty()) {
                            if (isNotEmpty()) append("   ")
                            append(item.college)
                        }
                    }
                    if (subInfo.isNotEmpty()) {
                        Text(
                            text = subInfo,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                // 右侧：成绩/未出分（主位）+ 学分 + chevron
                Column(horizontalAlignment = Alignment.End) {
                    if (notGraded) {
                        // 未出分：圆角小徽章，与整页标签风格统一
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "未出分",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            text = item.grade,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = gradeColor
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${item.credits}学分",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (hasDetail) {
                    com.buct.course.ui.system.AnimatedLineIcon(
                        com.buct.course.ui.system.AnimatedIconSpec.Chevron, Modifier.size(20.dp),
                        state = if (expanded) com.buct.course.ui.system.IconVisualState.Expanded else com.buct.course.ui.system.IconVisualState.Idle,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 展开区域：成绩构成进度条
            AnimatedVisibility(
                visible = expanded,
                enter = ModuleMotion.expand(reduced),
                exit = ModuleMotion.collapse(reduced)
            ) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    SystemDivider(alpha = 0.5f)
                    Spacer(modifier = Modifier.height(10.dp))

                    // 开课学期（未出分课程即"要完成的学期"）；无学期字段的课程行不显示
                    if (item.year.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.DateRange, contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "学期：$semesterLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 考试安排（有则显示时间/地点/座位）
                    if (exam != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.Schedule, contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "考试：${exam.examTime.ifBlank { "时间待定" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (exam.location.isNotBlank() || exam.seatNumber.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.LocationOn, contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = buildString {
                                        if (exam.location.isNotBlank()) append("地点：${exam.location}")
                                        if (exam.seatNumber.isNotBlank()) {
                                            if (isNotEmpty()) append("   ")
                                            append("座位：${exam.seatNumber}")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    if (components.isNotEmpty()) {
                        Text(
                            text = "成绩构成",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        components.forEachIndexed { index, comp ->
                            GradeComponentBar(
                                label = comp.label,
                                score = comp.score,
                                maxScore = 100f,
                                // 同一族浓淡阶梯，而不是紫/蓝/绿/橙/青五种循环色：
                                // 那五种颜色不携带任何语义，只是在卡片里制造噪声。
                                color = NeuPrimary.copy(
                                    alpha = (0.95f - index * 0.15f).coerceAtLeast(0.42f)
                                )
                            )
                            if (index < components.lastIndex) {
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                        }
                    } else if (item.detail.isBlank()) {
                        // 无分项时展示基本信息
                        Text(
                            text = "暂无分项详情",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                    if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)

                    // 元信息落到小芯片上（复用筛选面板那一枚）：原先绩点根本没露过面，
                    // 教学班只在"无分项"那条分支里以裸文字出现。
                    val metaChips = buildList {
                        if (item.gpa.isNotBlank() && item.gpa != "0" && item.gpa != "0.0") add("绩点 ${item.gpa}")
                        if (item.credits.isNotBlank()) add("${item.credits} 学分")
                        if (item.courseType.isNotBlank()) add(item.courseType)
                        if (item.teachingClass.isNotBlank()) add(item.teachingClass)
                    }
                    if (metaChips.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            metaChips.forEach { label ->
                                GlassFilterChip(
                                    label = label,
                                    selected = false,
                                    compact = true
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class GradeComponent(val label: String, val score: Float)

// 学期标签：xnm(2026) + xqm(3/12/16) → "2026-2027-1/2/3"
private fun formatSemesterLabel(yearRaw: String, termRaw: String): String {
    val year = yearRaw.toIntOrNull()
    val termLabel = when (termRaw) {
        "12" -> "2"
        "16" -> "3"
        "3" -> "1"
        "1" -> "1"
        else -> termRaw.ifEmpty { "--" }
    }
    return if (year != null) "$year-${year + 1}-$termLabel" else yearRaw.ifEmpty { "--" }
}

private fun parseGradeComponents(detail: String): List<GradeComponent> {
    return detail.replace('：', ':').split(Regex("\\s*[|；;]\\s*")).mapNotNull { part ->
        // 格式: "平时(30%): 90" 或 "平时: 90"
        val colonIdx = part.lastIndexOf(':')
        if (colonIdx < 0) return@mapNotNull null
        val label = part.substring(0, colonIdx).trim()
        val scoreStr = part.substring(colonIdx + 1).trim()
        val score = scoreStr.toFloatOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
        GradeComponent(label, score)
    }
}

@Composable
private fun GradeComponentBar(
    label: String,
    score: Float,
    maxScore: Float,
    color: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(80.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
        ) {
            val fill by animateFloatAsState(
                targetValue = (score / maxScore).coerceIn(0f, 1f),
                animationSpec = spring(dampingRatio = 0.9f, stiffness = 260f),
                label = "gradeBarFill"
            )
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction = fill)
                    .clip(RoundedCornerShape(6.dp))
                    .background(color)
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (score == score.toLong().toFloat()) score.toLong().toString()
                   else score.toString(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(36.dp),
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun ExamScheduleContent(
    exams: List<ExamItemUi>,
    semesters: List<String>,
    currentSemester: String,
    onSemesterChange: (String) -> Unit,
    isLoading: Boolean,
    error: String,
    listState: LazyListState,
    topInset: Dp,
    bottomInset: Dp,
    onAddExam: (() -> Unit)? = null,
    onEditExam: ((ExamItemUi) -> Unit)? = null
) {
    var hidePast by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    val visibleExams = remember(exams, hidePast) {
        if (hidePast) exams.filterNot { it.isPastExam() } else exams
    }
    // 学期选择器始终显示（即使当前学期暂无考试也能切换学期）
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(
            start = PagePadding,
            end = PagePadding,
            top = topInset,
            bottom = bottomInset
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(Modifier.moduleEntrance(1), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SemesterSelector(
                    semesters = semesters,
                    currentSemester = currentSemester,
                    onSemesterChange = onSemesterChange
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = hidePast,
                        onClick = { hidePast = !hidePast },
                        label = {
                            Text(
                                text = "隐藏已结束",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    if (onAddExam != null) {
                        TextButton(onClick = onAddExam) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("添加考试")
                        }
                    }
                }
            }
        }

        when {
            isLoading && visibleExams.isEmpty() -> {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        SystemLoadingState(text = "正在加载考试安排…")
                    }
                }
            }

            visibleExams.isEmpty() -> {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        SystemEmptyState(
                            title = if (error.isNotBlank()) "考试安排加载失败" else "暂无考试安排",
                            message = error.ifBlank { "点击刷新获取最新考试信息" }
                        )
                    }
                }
            }

            else -> {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SystemStatStrip(
                            items = listOf(
                                "考试数" to visibleExams.size.toString(),
                                "最近状态" to "已同步",
                                "查看方式" to "列表"
                            )
                        )
                        SystemSectionHeader(
                            title = "考试列表",
                            subtitle = "按时间顺序展示"
                        )
                    }
                }

                items(visibleExams) { exam ->
                    val editable = onEditExam != null && (exam.isCustom || exam.remoteKey.isNotBlank())
                    Box(
                        Modifier
                            .moduleEntrance(2)
                            .then(
                                if (editable) {
                                    Modifier.clickable { onEditExam?.invoke(exam) }
                                } else {
                                    Modifier
                                }
                            )
                    ) { ExamItemRow(exam = exam, editable = editable) }
                }
            }
        }
    }
}

@Composable
private fun ExamItemRow(
    exam: ExamItemUi,
    editable: Boolean = false
) {
    val semesterStart = com.buct.course.manager.ScheduleSettingsManager.getInstance().semesterStartDate
    val examWeek = com.buct.course.schedule.ScheduleDates.examWeek(exam.examTime, semesterStart)
    val examTone = examBadgeTone(exam.examName, examWeek)

    SystemCard(
        modifier = Modifier.fillMaxWidth()
    ) {
        val badgeText = examBadgeLabel(exam.examName, examWeek)
        // 归一化后标签都是 2–4 个字，基本不会再触发换行；保留兜底以防教务返回异常值。
        val stackedBadge = badgeText.length > 6
        if (stackedBadge) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = exam.courseName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SystemStatusBadge(text = badgeText, tone = examTone)
                    if (editable) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "编辑考试",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = exam.courseName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SystemStatusBadge(text = badgeText, tone = examTone)
                    if (editable) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "编辑考试",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        ExamDetailRow(
            icon = Icons.Default.Schedule,
            text = exam.examTime.ifBlank { "未提供考试时间" }
        )
        val examWeekLabel = com.buct.course.schedule.ScheduleDates.examWeekDayLabel(
            exam.examTime,
            com.buct.course.manager.ScheduleSettingsManager.getInstance().semesterStartDate
        )
        if (examWeekLabel != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.DateRange,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = examWeekLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        ExamDetailRow(
            icon = Icons.Default.LocationOn,
            text = buildString {
                append(exam.location.ifBlank { "未提供地点" })
                if (exam.seatNumber.isNotBlank()) {
                    append(" · 座位 ${exam.seatNumber}")
                }
            }
        )
        ExamDetailRow(
            icon = Icons.Default.Person,
            text = exam.teacher.ifBlank { "未提供教师信息" }
        )
    }
}

@Composable
private fun ExamDetailRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

fun getGradeColor(grade: String): Color {
    val score = grade.replace("[^0-9]".toRegex(), "").toIntOrNull()

    if (score != null) {
        return when {
            score >= 90 -> SemanticSuccess
            score >= 80 -> SemanticInfo
            score >= 70 -> SemanticWarning
            score >= 60 -> Color(0xFFB26A00)
            else -> SemanticDanger
        }
    }

    return when (grade) {
        "优秀" -> SemanticSuccess
        "良好" -> SemanticInfo
        "中等" -> SemanticWarning
        "及格" -> Color(0xFFB26A00)
        else -> SemanticDanger
    }
}
