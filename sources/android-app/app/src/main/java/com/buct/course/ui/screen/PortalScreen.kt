package com.buct.course.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.portal.PortalCalendarSnapshot
import com.buct.course.toolbox.portal.PortalClient
import com.buct.course.toolbox.portal.PortalLibrarySnapshot
import com.buct.course.toolbox.portal.PortalNewsColumn
import com.buct.course.toolbox.portal.PortalNewsSnapshot
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PortalData(
    val calendar: PortalCalendarSnapshot?,
    val library: PortalLibrarySnapshot?,
    val news: PortalNewsSnapshot?
)

/**
 * 信息门户原生页：校历、在借图书、校内资讯。
 *
 * 数据来自 i.buct.edu.cn / mnews.buct.edu.cn；校外由 WebVPN 自动接管。
 * 只读，不加载门户里的第三方业务页面。
 */
@Composable
fun PortalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<PortalData?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    suspend fun load() {
        loading = true
        error = null
        runCatching {
            val client = PortalClient()
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
            withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = client::importSidPortalCookies,
                authenticateWithSso = client::authenticateWithSso,
                loginWithSidCredentials = client::loginWithSidCredentials,
                exportCookies = client::exportSidPortalCookieHeader
            ) {
                val calendar = runCatching { client.fetchCalendarSnapshot(today) }.getOrNull()
                val library = runCatching { client.fetchBorrowedBooks() }.getOrNull()
                val news = runCatching { client.fetchAllNewsSnapshot(pageSize = 8) }.getOrNull()
                if (calendar == null && library == null && news == null) {
                    throw IllegalStateException("信息门户暂无可用数据，请检查校园网或稍后重试")
                }
                PortalData(calendar, library, news)
            }
        }.onSuccess { data = it }
            .onFailure { error = it.message ?: "信息门户加载失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    LaunchedEffect(data) {
        val current = data ?: return@LaunchedEffect
        val week = current.calendar?.currentTeachingWeek
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "portal",
            primary = if (week != null) "第 $week 周" else "校历",
            secondary = if (week != null) {
                "教学周 · 在借 ${current.library?.totalCount ?: 0} 本"
            } else {
                "校历 · 在借 ${current.library?.totalCount ?: 0} 本"
            }
        )
    }

    GlassPageScaffold(
        title = "信息门户",
        subtitle = "校历、图书馆在借与校内资讯分开查看",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新信息门户", onClick = {
                    scope.launch { load() }
                })
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            error?.let { ToolboxErrorCard(it) }
            val current = data
            if (current == null) {
                if (loading) ToolboxLoadingCard("正在登录信息门户并读取校历与资讯…")
                else ToolboxEmptyCard("暂无信息门户数据。请点右上角刷新重试。")
            } else {
                SystemCompactSegmentedControl(
                    options = listOf("校历", "图书馆", "资讯"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth()
                )
                when (tab) {
                    0 -> {
                        if (current.calendar == null) {
                            ToolboxEmptyCard("暂无校历数据。")
                        } else {
                            PortalCalendarCard(current.calendar)
                        }
                    }
                    1 -> {
                        ToolboxSectionTitle("图书馆在借", "${current.library?.totalCount ?: 0} 本")
                        if (current.library == null || current.library.books.isEmpty()) {
                            ToolboxEmptyCard("当前没有在借图书。")
                        } else {
                            current.library.books.take(20).forEach { book ->
                                ToolboxCard {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Outlined.LocalLibrary,
                                            contentDescription = null,
                                            tint = Color(0xFF0A84FF),
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text(
                                            text = book.title.ifBlank { "图书" },
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (book.borrowDate.isNotBlank()) ToolboxInfoRow("借出", book.borrowDate)
                                    if (book.dueDate.isNotBlank()) ToolboxInfoRow("应还", book.dueDate, Color(0xFFFF9F0A))
                                }
                            }
                        }
                    }
                    else -> {
                        val news = current.news
                        if (news == null) {
                            ToolboxEmptyCard("暂无资讯数据。")
                        } else {
                            PortalNewsColumn.entries.forEach { column ->
                                val page = news.columns[column.columnId] ?: return@forEach
                                if (page.articles.isEmpty()) return@forEach
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Outlined.Newspaper,
                                        contentDescription = null,
                                        tint = Color(0xFFAF52DE),
                                        modifier = Modifier.size(19.dp)
                                    )
                                    Spacer(Modifier.size(8.dp))
                                    Text(
                                        text = column.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                page.articles.take(8).forEach { article ->
                                    ToolboxCard {
                                        Text(
                                            text = article.title.ifBlank { "资讯" },
                                            style = MaterialTheme.typography.bodyLarge,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = listOf(article.sourceOrg, article.publishTimeText())
                                                .filter { it.isNotBlank() }.joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (article.summary.isNotBlank()) {
                                            Text(
                                                text = article.summary,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                lineHeight = 18.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PortalCalendarCard(calendar: PortalCalendarSnapshot) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.CalendarMonth,
                contentDescription = null,
                tint = Color(0xFF34C759),
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.size(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "第 ${calendar.currentTeachingWeek} 教学周",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "${calendar.beginDate} ~ ${calendar.endDate}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        val upcoming = calendar.holidays
            .filter { it.isHoliday && it.date >= calendar.beginDate }
            .sortedBy { it.date }
            .take(6)
        if (upcoming.isNotEmpty()) {
            upcoming.forEach { holiday ->
                ToolboxInfoRow("第${holiday.teachingWeek}周 ${holiday.date}", holiday.holidayName)
            }
        }
    }
}

private fun com.buct.course.toolbox.portal.PortalNewsArticle.publishTimeText(): String {
    if (publishTimestampMs <= 0L) return ""
    return SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(publishTimestampMs))
}
