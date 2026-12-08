package com.buct.course.ui.screen

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.buct.course.manager.UserManager
import com.buct.course.schedule.ScheduleCacheStore
import com.buct.course.schedule.ScheduleDates
import com.buct.course.schedule.ScheduleReminderScheduler
import com.buct.course.schedule.ScheduleWeeks
import com.buct.course.toolbox.ToolboxModule
import com.buct.course.toolbox.ToolboxModuleState
import com.buct.course.toolbox.ToolboxModules
import com.buct.course.toolbox.ToolboxPreview
import com.buct.course.toolbox.ToolboxPreviewRefresher
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.campusnet.CampusNetRepository
import com.buct.course.toolbox.finance.FinanceCache
import com.buct.course.toolbox.homework.HomeworkStore
import com.buct.course.toolbox.homework.isExpired
import com.buct.course.toolbox.homework.isFinished
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.homework.semesterStartMillis
import com.buct.course.toolbox.toolboxMoney
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SectionSpacing
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private data class ToolboxSnapshot(
    val previews: Map<String, ToolboxPreview>,
    val homeworkPending: Int? = null,
    val courseWeekCount: Int? = null,
    val courseWeek: Int? = null,
    val financeOwe: Double? = null
)

private data class ToolboxQuickStat(
    val moduleId: String,
    val label: String,
    val value: String,
    val accent: Color
)

@Composable
fun ToolboxHomeScreen(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val user = remember(context) { UserManager.getInstance().apply { init(context) } }
    val accountKey = remember(user) { user.currentAccountKey.ifBlank { user.currentAccountStorageKey } }
    val scope = rememberCoroutineScope()
    var snapshot by remember(accountKey) { mutableStateOf(loadToolboxSnapshot(context, user)) }
    var refreshing by remember(accountKey) { mutableStateOf(false) }
    var refreshingModules by remember(accountKey) { mutableStateOf<Set<String>>(emptySet()) }
    var refreshNote by remember(accountKey) { mutableStateOf<String?>(null) }
    var refreshNoteOk by remember(accountKey) { mutableStateOf(true) }
    var scsAutoTried by remember(accountKey) { mutableStateOf(false) }

    val runRefresh: (Collection<String>?, Boolean) -> Unit = { moduleIds, silent ->
        if (!refreshing) {
            refreshing = true
            if (!silent) refreshNote = null
            scope.launch {
                val results = ToolboxPreviewRefresher.refreshAll(
                    context = context,
                    user = user,
                    moduleIds = moduleIds,
                    onStart = { moduleId ->
                        refreshingModules = refreshingModules + moduleId
                    },
                    onResult = { moduleId, preview ->
                        refreshingModules = refreshingModules - moduleId
                        if (preview != null) {
                            snapshot = snapshot.copy(
                                previews = snapshot.previews + (moduleId to preview)
                            )
                        }
                    }
                )
                // 兜底重读：作业/财务等顶部数字来自缓存字段，单靠 preview 更新不够。
                snapshot = loadToolboxSnapshot(context, user)
                refreshing = false
                if (!silent) {
                    val failed = results.count { !it.success }
                    refreshNoteOk = failed == 0
                    refreshNote = when {
                        results.isEmpty() -> "暂无可刷新的速览"
                        failed == 0 -> "速览已刷新"
                        failed == results.size -> "刷新失败，请检查网络后重试"
                        else -> "已刷新 ${results.size - failed} 项，${failed} 项失败"
                    }
                }
            }
        }
    }

    val refreshPreviews: () -> Unit = { runRefresh(null, false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, accountKey) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                snapshot = loadToolboxSnapshot(context, user)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(refreshNote) {
        if (refreshNote != null) {
            delay(5_000)
            refreshNote = null
        }
    }

    // 第二课堂当前学期往往还没出分，旧摘要可能停在“—”。
    // 进入工具箱时静默补一次上学期成绩，用户不用点进模块也能看到。
    LaunchedEffect(accountKey) {
        if (!scsAutoTried) {
            scsAutoTried = true
            val scsPreview = snapshot.previews["scs"]
            if (scsPreview == null || scsPreview.primary.isBlank() || scsPreview.primary == "—") {
                runRefresh(listOf("scs"), true)
            }
        }
    }

    GlassPageScaffold(
        title = "工具箱",
        subtitle = "校园服务与常用工具",
        actions = {
            if (refreshing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(
                    icon = Icons.Filled.Refresh,
                    contentDescription = "刷新速览",
                    onClick = refreshPreviews
                )
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = PagePadding,
                end = PagePadding,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            refreshNote?.let { note ->
                item {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (refreshNoteOk) Color(0xFF34C759) else Color(0xFFFF9F0A),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
            item {
                ToolboxAccountHeader(
                    name = user.studentName.orEmpty(),
                    school = user.currentSchool?.name.orEmpty(),
                    stats = quickStats(snapshot),
                    onOpen = onOpen
                )
            }
            ToolboxModules.groups().forEach { (group, modules) ->
                item {
                    Text(
                        text = group,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                    )
                }
                items(modules, key = { it.id }) { module ->
                    ToolboxModuleCard(
                        module = module,
                        preview = snapshot.previews[module.id],
                        refreshing = module.id in refreshingModules,
                        onClick = { onOpen(module.id) }
                    )
                }
            }
        }
    }
}

private fun quickStats(snapshot: ToolboxSnapshot): List<ToolboxQuickStat> {
    val homework = snapshot.homeworkPending?.let { "$it 项" } ?: "—"
    val courses = snapshot.courseWeekCount?.let { "$it 门" } ?: "—"
    val courseLabel = if (snapshot.courseWeek == null) "本学期课程" else "本周课程"
    val ecard = snapshot.previews["ecard"]?.primary ?: "—"
    val finance = snapshot.financeOwe?.let { "¥${toolboxMoney(it)}" } ?: "—"
    return listOf(
        ToolboxQuickStat(ToolboxModules.HOMEWORK, "待交作业", homework, Color(0xFFFF9F0A)),
        ToolboxQuickStat(ToolboxModules.COURSES, courseLabel, courses, Color(0xFF0A84FF)),
        ToolboxQuickStat(ToolboxModules.ECARD, "校园卡", ecard, Color(0xFFFF9F0A)),
        ToolboxQuickStat("finance", "财务欠缴", finance, if ((snapshot.financeOwe ?: 0.0) > 0.0) Color(0xFFFF453A) else Color(0xFF34C759))
    )
}

private fun loadToolboxSnapshot(context: Context, user: UserManager): ToolboxSnapshot {
    val now = System.currentTimeMillis()
    val accountKey = user.currentAccountKey.ifBlank { user.currentAccountStorageKey }
    val previews = ToolboxPreviewStore.readAll(context, accountKey).toMutableMap()

    // 作业：直接读持久化快照，不依赖用户刚打开过作业页。
    var homeworkPending: Int? = null
    runCatching {
        val store = HomeworkStore(context, user.currentAccountStorageKey)
        val homework = store.readSnapshot()
        val tasks = store.readTasks()
        val muted = store.readMutedCourses()
        val start = semesterStartMillis(now)
        val pendingHomeworks = homework.homeworks.filter {
            it.isRelevant(start) && !it.isFinished() && !it.isExpired(now) && !muted.contains(it.courseName.trim())
        }
        val pendingTests = homework.tests.filter {
            it.isRelevant(start) && !it.isFinished() && !it.isExpired(now) && !muted.contains(it.courseName.trim())
        }
        val local = tasks.count { !it.completed && !muted.contains(it.courseName.trim()) }
        homeworkPending = pendingHomeworks.size + pendingTests.size + local
        previews[ToolboxModules.HOMEWORK] = ToolboxPreview(
            primary = "$homeworkPending 项",
            secondary = "待交 · 作业 ${pendingHomeworks.size} · 测验 ${pendingTests.size}",
            updatedAt = now
        )
    }

    // 课程：直接读当前学期课表缓存，并按当前教学周过滤。
    var courseWeekCount: Int? = null
    var courseWeek: Int? = null
    var courseTotal = 0
    runCatching {
        val preferences = context.getSharedPreferences("schedule_cache", Context.MODE_PRIVATE)
        val cache = ScheduleCacheStore(context, preferences)
        val school = user.currentSchool?.id.orEmpty()
        if (school.isNotBlank()) {
            val courses = cache.currentCourses(user.currentAccountStorageKey, school)
            courseTotal = courses.size
            if (courses.isNotEmpty()) {
                val term = cache.currentTerm(user.currentAccountStorageKey, school)
                val timeBase = ScheduleReminderScheduler.get(context)
                    .timeBase(user.currentAccountStorageKey, term.id)
                val week = ScheduleDates.weekAt(timeBase?.firstWeekDate, now)
                courseWeek = week
                courseWeekCount = if (week == null) {
                    courses.size
                } else {
                    courses.count { ScheduleWeeks.parse(it.weeks).visibleIn(week) }
                }
                previews[ToolboxModules.COURSES] = ToolboxPreview(
                    primary = "$courseWeekCount 门",
                    secondary = if (week == null) "当前学期 · 共 $courseTotal 门" else "本周 · 第 $week 周",
                    updatedAt = now
                )
            }
        }
    }

    // 财务：先展示上次成功同步的欠缴金额，避免必须点进财务页才知道。
    var financeOwe: Double? = null
    runCatching {
        val userId = user.studentId.ifBlank { user.username }
        val finance = FinanceCache.load(context, userId)
        if (finance != null) {
            val owe = finance.cost.sumOf { it.oweYuan }
            val should = finance.cost.sumOf { it.shouldYuan }
            financeOwe = owe
            previews["finance"] = ToolboxPreview(
                primary = "¥${toolboxMoney(owe)}",
                secondary = "欠缴 · 应缴 ¥${toolboxMoney(should)}",
                updatedAt = finance.savedAt
            )
        }
    }

    // 校园网：仓库本身就有上次查询缓存。
    runCatching {
        val status = CampusNetRepository(context).cached() ?: return@runCatching
        previews[ToolboxModules.CAMPUS_NET] = ToolboxPreview(
            primary = if (status.online) "在线" else "未在线",
            secondary = "累计 ${formatTraffic(status.monthBytes)}",
            updatedAt = status.capturedAtMillis
        )
    }

    return ToolboxSnapshot(
        previews = previews,
        homeworkPending = homeworkPending,
        courseWeekCount = courseWeekCount,
        courseWeek = courseWeek,
        financeOwe = financeOwe
    )
}

@Composable
private fun ToolboxAccountHeader(
    name: String,
    school: String,
    stats: List<ToolboxQuickStat>,
    onOpen: (String) -> Unit
) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = name.take(1).ifBlank { "我" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = name.ifBlank { "当前账号" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = school.ifBlank { "校园服务按账号隔离" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(glassBorderColor())
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            stats.forEachIndexed { index, stat ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onOpen(stat.moduleId) }
                        .padding(vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stat.value,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = stat.accent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stat.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (index != stats.lastIndex) {
                    Box(
                        Modifier
                            .width(1.dp)
                            .height(30.dp)
                            .background(glassBorderColor())
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolboxModuleCard(
    module: ToolboxModule,
    preview: ToolboxPreview?,
    refreshing: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(22.dp)
    val ready = module.state == ToolboxModuleState.READY
    val primary = preview?.primary
    val secondary = preview?.secondary?.takeIf { it.isNotBlank() } ?: module.subtitle
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .background(module.iconTint.copy(alpha = 0.13f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = module.icon,
                contentDescription = null,
                tint = module.iconTint,
                modifier = Modifier.size(23.dp)
            )
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = module.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!ready) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = "重写中",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFF9F0A),
                        modifier = Modifier
                            .background(Color(0xFFFF9F0A).copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (refreshing) {
            Spacer(Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.6.dp,
                color = module.iconTint
            )
        } else if (primary != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = primary,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                color = module.iconTint,
                maxLines = 1,
                softWrap = false
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp)
        )
    }
}

private fun formatTraffic(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (index == 0) {
        "${value.toLong()} ${units[index]}"
    } else {
        String.format(Locale.CHINA, "%.1f %s", value, units[index])
    }
}

@Composable
fun ToolboxComingSoonScreen(module: ToolboxModule, onBack: () -> Unit) {
    GlassPageScaffold(
        title = module.title,
        subtitle = "按新架构重写中",
        onBack = onBack
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 32.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(76.dp)
                    .background(module.iconTint.copy(alpha = 0.13f), RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = module.icon,
                    contentDescription = null,
                    tint = module.iconTint,
                    modifier = Modifier.size(38.dp)
                )
            }
            Text(
                text = module.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "这个入口不会打开旧平台页面。数据层会先按账号隔离、原子落盘，再接页面和同步。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 22.sp
            )
            Spacer(Modifier.size(SectionSpacing))
            Text(
                text = "先把工具箱骨架和校园网跑通，其余模块按顺序接入。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
