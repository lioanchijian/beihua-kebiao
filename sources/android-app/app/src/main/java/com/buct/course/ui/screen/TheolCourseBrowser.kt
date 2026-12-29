package com.buct.course.ui.screen

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buct.course.schedule.ScheduleCourseRecord
import com.buct.course.toolbox.homework.HomeworkSnapshot
import com.buct.course.toolbox.homework.courseCards
import com.buct.course.toolbox.homework.TheolCourseCard
import com.buct.course.toolbox.homework.isExpired
import com.buct.course.toolbox.homework.isFinished
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.theol.TheolResourceItem
import com.buct.course.ui.system.LiquidButton
import com.buct.course.ui.system.SystemCompactSegmentedControl

/** 切换到学校网页再返回时，保留课堂、分栏和已加载的课程。只在当前账号的作业页存活。 */
internal class TheolBrowserState {
    var cards by mutableStateOf<List<TheolCourseCard>>(emptyList())
        private set
    var loading by mutableStateOf(false)
    var progress by mutableStateOf("")
    var error by mutableStateOf<String?>(null)
    var loadedAt by mutableStateOf<Long?>(null)
    var selected by mutableStateOf<TheolCourseCard?>(null)
        private set
    var lid by mutableStateOf<String?>(null)
    var tab by mutableIntStateOf(0)

    fun show(next: List<TheolCourseCard>) {
        cards = next
        val name = selected?.scheduleName ?: return
        val updated = next.firstOrNull { it.scheduleName == name }
        if (updated == null) close() else selected = updated
    }

    fun open(card: TheolCourseCard, classroom: String?) {
        selected = card
        lid = classroom
        tab = 0
    }

    fun close() {
        selected = null
        lid = null
    }
}

internal fun interface TheolCourseLoader {
    suspend fun load(
        courses: List<ScheduleCourseRecord>,
        progress: (String) -> Unit,
        onCourse: (TheolCourseCard) -> Unit
    ): Result<List<TheolCourseCard>>
}

/** 放在列表和详情外层，点进已缓存的课堂时，资料读取仍可继续。 */
@Composable
internal fun LoadTheolCourses(
    scheduleCourses: List<ScheduleCourseRecord>,
    state: TheolBrowserState,
    snapshot: HomeworkSnapshot,
    syncing: Boolean,
    syncEnabled: Boolean,
    loader: TheolCourseLoader
) {
    LaunchedEffect(state, snapshot, syncing, syncEnabled) {
        if (!syncEnabled) {
            state.error = null
            state.loadedAt = null
            state.show(snapshot.courseCards(scheduleCourses))
            return@LaunchedEffect
        }
        if (scheduleCourses.isEmpty() || state.loadedAt == snapshot.syncedAt && !syncing) return@LaunchedEffect
        if (state.cards.isEmpty() || state.loadedAt != snapshot.syncedAt) {
            val local = snapshot.courseCards(scheduleCourses)
            if (local.isNotEmpty()) state.show(local)
        }
        if (syncing) return@LaunchedEffect
        state.loading = true
        state.error = null
        try {
            loader.load(
                courses = scheduleCourses,
                progress = { state.progress = it },
                onCourse = { card ->
                    state.show(state.cards.filterNot { it.scheduleName == card.scheduleName } + card)
                }
            ).onSuccess { cards ->
                state.show(cards)
                state.loadedAt = if (cards.any { it.partialCatalog }) null else snapshot.syncedAt
            }.onFailure {
                state.error = if (state.cards.isEmpty()) "课程资料加载失败，请稍后刷新。" else "暂时无法更新课程，已保留上次记录。"
            }
        } finally {
            state.loading = false
            state.progress = ""
        }
    }
}

@Composable
internal fun TheolCourseBrowser(
    scheduleCourses: List<ScheduleCourseRecord>,
    state: TheolBrowserState,
    syncing: Boolean,
    syncEnabled: Boolean,
    onRefresh: () -> Unit
) {
    val loading = state.loading
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("本学期课程", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "按课表 ${scheduleCourses.distinctBy { it.name.trim() }.size} 门课匹配北化在线，作业和测验只显示当前学期",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LiquidButton(onClick = onRefresh, enabled = syncEnabled && !loading && !syncing, minHeight = 40.dp) {
            Text(if (loading || syncing) "同步中" else "刷新", style = MaterialTheme.typography.labelLarge)
        }
    }
    if (loading) {
        ToolboxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(state.progress.ifBlank { "正在读取北化在线课程…" }, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    state.error?.let { ToolboxErrorCard(it) }
    if (scheduleCourses.isEmpty() && !loading) {
        ToolboxEmptyCard("还没有本学期课表。先在课表页刷新一次，再回来匹配北化在线课程。")
    }
    if (!loading && !syncing && scheduleCourses.isNotEmpty() && state.cards.isEmpty() && state.error == null) {
        ToolboxEmptyCard(if (syncEnabled) "正在准备课程列表…" else "本机暂无课堂记录，请开启在线同步后刷新。")
    }
    state.cards.sortedBy { it.scheduleName }.forEach { card ->
        TheolCourseSummaryCard(card) { state.open(card, it) }
    }
}

@Composable
internal fun TheolCourseSummaryCard(card: TheolCourseCard, onOpen: (String?) -> Unit) {
    val now = System.currentTimeMillis()
    val pendingHw = card.homeworks.count { it.isRelevant(now) && !it.isFinished() && !it.isExpired(now) }
    val pendingTests = card.tests.count { it.isRelevant(now) && !it.isFinished() && !it.isExpired(now) }
    val resources = card.resourceCount
    val single = card.classrooms.singleOrNull()
    val multiple = card.classrooms.size > 1
    ToolboxCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    card.scheduleName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val teacher = when {
                    multiple -> if (card.classrooms.any { it.teacher.isNotBlank() }) "按主讲教师查看" else "按课堂查看"
                    !single?.teacher.isNullOrBlank() -> "主讲教师  ${single?.teacher}"
                    card.scheduleTeacher.isNotBlank() -> "课表教师  ${card.scheduleTeacher}"
                    else -> ""
                }
                if (teacher.isNotEmpty()) {
                    Text(teacher, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (single != null && single.courseName != card.scheduleName) {
                    Text("北化在线 · ${single.courseName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ToolboxBadge(
                when {
                    multiple -> "${card.classrooms.size} 个课堂"
                    card.unbuilt -> "尚未建课"
                    card.cachedOnly -> "上次同步"
                    card.matched -> "已匹配"
                    card.partialCatalog -> "待刷新"
                    else -> "未匹配"
                },
                if (card.matched && !card.unbuilt && !card.cachedOnly) Color(0xFF34C759) else Color(0xFF8E8E93)
            )
        }
        if (card.error.isNotBlank()) Text(card.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (!card.matched) return@ToolboxCard
        if (card.unbuilt && !multiple && card.homeworks.isEmpty() && card.tests.isEmpty()) {
            Text("北化在线课程尚未建设。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@ToolboxCard
        }
        if (multiple) {
            card.classrooms.forEach { room ->
                val count = card.homeworks.count { it.lid == room.lid && it.isRelevant(now) }
                LiquidButton(onClick = { onOpen(room.lid) }, modifier = Modifier.fillMaxWidth()) {
                    val label = card.labelFor(room.lid)
                    Text(
                        label,
                        modifier = Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    val summary = when {
                        room.lid in card.unbuiltLids -> "尚未建课"
                        room.lid in card.cachedLids -> "上次同步 · $count 项作业"
                        "作业" in card.failures[room.lid].orEmpty() -> "作业待刷新"
                        else -> "$count 项作业"
                    }
                    Text(summary, style = MaterialTheme.typography.labelMedium)
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, modifier = Modifier.size(18.dp))
                }
            }
        }
        val resourcesLabel = when {
            card.cachedOnly -> "上次同步"
            card.cachedLids.isNotEmpty() || "资料" in card.failedSections -> "资料待刷新"
            else -> "资料 $resources"
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val stats = listOf(
                if ("作业" in card.failedSections) "作业待刷新" else "待交作业 $pendingHw",
                if ("测验" in card.failedSections) "测验待刷新" else "待做测验 $pendingTests",
                resourcesLabel
            )
            stats.forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LiquidButton(onClick = { onOpen(null) }, minHeight = 40.dp) {
            Text(
                if (multiple) "查看全部 · ${card.homeworks.count { it.isRelevant(now) }} 项作业" else "查看课程资料",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
internal fun TheolCourseDetail(
    state: TheolBrowserState,
    onOpen: (title: String, url: String, lid: String) -> Unit
) {
    val course = state.selected ?: return
    val card = course.forClassroom(state.lid)
    if (card == null) {
        ToolboxErrorCard("当前课堂已变更，请返回课程列表重新选择。")
        return
    }
    val now = System.currentTimeMillis()
    val homeworks = card.homeworks.filter { it.isRelevant(now) }
    val tests = card.tests.filter { it.isRelevant(now) }
    if (course.classrooms.size > 1) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassFilterChip("全部课堂", selected = state.lid == null, onClick = { state.lid = null })
            course.classrooms.forEach { room ->
                GlassFilterChip(course.labelFor(room.lid), selected = state.lid == room.lid, onClick = { state.lid = room.lid })
            }
        }
    }
    SystemCompactSegmentedControl(
        options = listOf("作业 ${homeworks.size}", "测验 ${tests.size}",
            if (card.cachedOnly || card.cachedLids.isNotEmpty() || "资料" in card.failedSections) "资料" else "资料 ${card.resourceCount}"),
        selectedIndex = state.tab,
        onSelect = { state.tab = it },
        modifier = Modifier.fillMaxWidth()
    )
    if (card.error.isNotBlank()) ToolboxErrorCard(card.error)
    if (card.unbuilt) {
        if (homeworks.isEmpty() && tests.isEmpty() && card.resourcePages.isEmpty()) {
            ToolboxEmptyCard("北化在线课程尚未建设。")
            return
        }
        Text("北化在线提示课程尚未建设，仍保留已读取的记录。", style = MaterialTheme.typography.bodySmall)
    }
    if (card.cachedOnly) {
        val loading = state.loading && state.error == null
        if (state.tab == 2) {
            ToolboxEmptyCard(when {
                loading -> "正在加载课堂资料…"
                card.partialCatalog -> "本次未读取到该课堂的资料，请稍后刷新。"
                else -> "课程资料需要联网后刷新。"
            })
            return
        }
        Text("正在显示本机记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    when (state.tab) {
        0 -> {
            if (homeworks.isEmpty() && !card.partialCatalog && "作业" !in card.failedSections) {
                ToolboxEmptyCard(if (card.cachedOnly) "本机暂无这门课的作业记录。" else "本学期这门课没有作业。")
            } else {
                homeworks.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }.forEach { item ->
                    HomeworkOnlineCard(item, teacher = course.labelFor(item.lid)) { title, url -> onOpen(title, url, item.lid) }
                }
            }
        }
        1 -> {
            if (tests.isEmpty() && !card.partialCatalog && "测验" !in card.failedSections) {
                ToolboxEmptyCard(if (card.cachedOnly) "本机暂无这门课的测验记录。" else "本学期这门课没有测验。")
            } else {
                tests.sortedBy { it.endTimeMillis ?: Long.MAX_VALUE }.forEach { item ->
                    HomeworkTestCard(item, teacher = course.labelFor(item.lid)) { title, url -> onOpen(title, url, item.lid) }
                }
            }
        }
        else -> {
            if (card.resourcePages.none { it.items.isNotEmpty() || it.currentUrl.isNotBlank() } && !card.partialCatalog && "资料" !in card.failedSections) {
                ToolboxEmptyCard("北化在线这门课还没有资料。")
            }
            for (page in card.resourcePages) {
                val teacher = course.labelFor(page.lid)
                if (teacher.isNotBlank() && course.classrooms.size > 1 && state.lid == null) {
                    ToolboxSectionTitle(teacher, "${page.items.size} 项资料")
                }
                if (page.items.isEmpty() && page.currentUrl.isNotBlank()) {
                    ToolboxCard(modifier = Modifier.fillMaxWidth().clickable {
                        onOpen(onlineCourseLabel(page.courseName, teacher), page.currentUrl, page.lid)
                    }) {
                        Text("打开课程资料目录", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    }
                }
                page.items.forEach { item ->
                    TheolResourceCard(item) {
                        onOpen(onlineCourseLabel(item.name.ifBlank { "课程资料" }, teacher), item.previewUrl.ifBlank { item.url }, page.lid)
                    }
                }
            }
        }
    }
}

@Composable
private fun TheolResourceCard(item: TheolResourceItem, onClick: () -> Unit) {
    ToolboxCard(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    item.name.ifBlank { "未命名资料" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOfNotNull(
                    item.sizeText.takeIf { it.isNotBlank() },
                    item.updatedAt.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.size(8.dp))
            ToolboxBadge(
                if (item.isFolder) "文件夹" else item.fileExt.ifBlank { "资料" }.uppercase(),
                if (item.isFolder) Color(0xFF0A84FF) else Color(0xFF8E8E93)
            )
        }
    }
}
