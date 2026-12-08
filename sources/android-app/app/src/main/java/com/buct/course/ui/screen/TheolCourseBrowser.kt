package com.buct.course.ui.screen

import android.content.Context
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buct.course.schedule.ScheduleCourseRecord
import com.buct.course.toolbox.homework.TheolCourseCard
import com.buct.course.toolbox.homework.TheolCourseRepository
import com.buct.course.toolbox.homework.isFinished
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.theol.TheolResourceItem
import com.buct.course.ui.system.SystemCompactSegmentedControl
import kotlinx.coroutines.launch

/**
 * “正在上的课”：课表课程为准，北化在线只负责补作业、测验和资料。
 * 页面在外层 HomeworkScreen 的滚动容器里复用，不额外套一层 Scaffold。
 */
@Composable
internal fun TheolCourseBrowser(
    context: Context,
    username: String,
    password: String?,
    accountKey: String,
    scheduleCourses: List<ScheduleCourseRecord>,
    onOpen: (title: String, url: String, lid: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loading by remember(accountKey) { mutableStateOf(false) }
    var progress by remember(accountKey) { mutableStateOf("") }
    var error by remember(accountKey) { mutableStateOf<String?>(null) }
    var cards by remember(accountKey) { mutableStateOf<List<TheolCourseCard>>(emptyList()) }
    var loaded by remember(accountKey) { mutableStateOf(false) }
    var selectedLid by remember(accountKey) { mutableStateOf<String?>(null) }

    suspend fun load() {
        if (loading) return
        loading = true
        error = null
        cards = emptyList()
        val repo = TheolCourseRepository(context, username, password)
        repo.load(
            scheduleCourses = scheduleCourses,
            onProgress = { progress = it },
            onCourse = { card ->
                cards = cards.filterNot { it.scheduleName == card.scheduleName } + card
            }
        ).onSuccess {
            cards = it
            loaded = true
        }.onFailure {
            error = it.message ?: "课程资料加载失败"
        }
        loading = false
        progress = ""
    }

    LaunchedEffect(accountKey, scheduleCourses) {
        if (!loaded && scheduleCourses.isNotEmpty()) load()
    }

    val selected = cards.firstOrNull { it.lid == selectedLid }
    if (selected != null) {
        TheolCourseDetail(
            card = selected,
            onBack = { selectedLid = null },
            onOpen = onOpen
        )
        return
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("本学期课程", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "按课表 ${scheduleCourses.size} 门课匹配北化在线，作业和测验只显示当前学期",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        TextButton(onClick = { scope.launch { load() } }, enabled = !loading) {
            Text(if (loading) "同步中" else "刷新")
        }
    }
    if (loading) {
        ToolboxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(progress.ifBlank { "正在读取北化在线课程…" }, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    error?.let { ToolboxErrorCard(it) }
    if (scheduleCourses.isEmpty() && !loading) {
        ToolboxEmptyCard("还没有本学期课表。先在课表页刷新一次，再回来匹配北化在线课程。")
    }
    if (!loading && scheduleCourses.isNotEmpty() && cards.isEmpty() && error == null) {
        ToolboxEmptyCard("正在准备课程列表…")
    }
    cards.sortedBy { it.scheduleName }.forEach { card ->
        TheolCourseSummaryCard(card) { selectedLid = card.lid }
    }
}

@Composable
private fun TheolCourseSummaryCard(card: TheolCourseCard, onOpen: () -> Unit) {
    val now = System.currentTimeMillis()
    val pendingHw = card.homeworks.count { it.isRelevant(now) && !it.isFinished() }
    val pendingTests = card.tests.count { it.isRelevant(now) && !it.isFinished() }
    val resources = card.resources.size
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
                if (card.scheduleTeacher.isNotBlank()) {
                    Text(card.scheduleTeacher, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (card.matched && card.onlineName.isNotBlank() && card.onlineName != card.scheduleName) {
                    Text("北化在线：${card.onlineName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ToolboxBadge(
                if (card.matched) "已匹配" else "未匹配",
                if (card.matched) Color(0xFF34C759) else Color(0xFF8E8E93)
            )
        }
        if (card.matched) {
            Text(
                "待交 $pendingHw 项作业 · 待完成 $pendingTests 项测验 · 资料 $resources 项",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = onOpen, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("查看课程资料")
            }
        } else {
            Text("北化在线没有同名课程，可能还没开课或课程名不一致。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TheolCourseDetail(
    card: TheolCourseCard,
    onBack: () -> Unit,
    onOpen: (title: String, url: String, lid: String) -> Unit
) {
    var tab by remember(card.lid) { mutableIntStateOf(0) }
    val now = System.currentTimeMillis()
    val homeworks = card.homeworks.filter { it.isRelevant(now) }
    val tests = card.tests.filter { it.isRelevant(now) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("‹ 本学期课程")
        }
        Spacer(Modifier.weight(1f))
        ToolboxBadge(card.onlineName.ifBlank { "未匹配" }, if (card.matched) Color(0xFF34C759) else Color(0xFF8E8E93))
    }
    Text(card.scheduleName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    if (card.scheduleTeacher.isNotBlank()) {
        Text(card.scheduleTeacher, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SystemCompactSegmentedControl(
        options = listOf("作业 ${homeworks.size}", "测验 ${tests.size}", "资料 ${card.resources.size}"),
        selectedIndex = tab,
        onSelect = { tab = it },
        modifier = Modifier.fillMaxWidth()
    )
    when (tab) {
        0 -> {
            if (homeworks.isEmpty()) {
                ToolboxEmptyCard("本学期这门课没有作业。")
            } else {
                homeworks.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }.forEach { item ->
                    HomeworkOnlineCard(item) { title, url -> onOpen(title, url, card.lid) }
                }
            }
        }
        1 -> {
            if (tests.isEmpty()) {
                ToolboxEmptyCard("本学期这门课没有测验。")
            } else {
                tests.sortedBy { it.endTimeMillis ?: Long.MAX_VALUE }.forEach { item ->
                    HomeworkTestCard(item) { title, url -> onOpen(title, url, card.lid) }
                }
            }
        }
        else -> {
            if (card.resources.isEmpty()) {
                if (card.resourceUrl.isNotBlank()) {
                    ToolboxCard(modifier = Modifier.fillMaxWidth().clickable {
                        onOpen(card.onlineName.ifBlank { card.scheduleName }, card.resourceUrl, card.lid)
                    }) {
                        Text("打开课程资料目录", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    ToolboxEmptyCard("北化在线这门课还没有资料。")
                }
            } else {
                card.resources.forEach { item ->
                    TheolResourceCard(item) {
                        onOpen(item.name.ifBlank { "课程资料" }, item.previewUrl.ifBlank { item.url }, card.lid)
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
