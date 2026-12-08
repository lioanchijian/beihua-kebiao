package com.buct.course.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.NotificationsActive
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
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.jwnotice.JwAnnouncementDetail
import com.buct.course.toolbox.jwnotice.JwAnnouncementItem
import com.buct.course.toolbox.jwnotice.JwNoticeClient
import com.buct.course.toolbox.jwnotice.JwNoticeSnapshot
import com.buct.course.toolbox.jwnotice.JwReminderCategory
import com.buct.course.toolbox.jwnotice.JwReminderItem
import com.buct.course.toolbox.jwnotice.jwReminderCategoryLabel
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 教务消息原生页：调停课提醒 + 通知公告。
 *
 * 先复用 sidportal 会话走 WebVPN；没有会话时才用当前账号的教务密码做一次统一认证。
 * 页面只读，不执行教务系统的写操作。
 */
@Composable
fun JwNoticeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val client = remember { JwNoticeClient() }
    val coroutineScope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<JwNoticeSnapshot?>(null) }
    var detail by remember { mutableStateOf<JwAnnouncementDetail?>(null) }
    var loading by remember { mutableStateOf(false) }
    var loadingDetail by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    suspend fun load() {
        loading = true
        error = null
        runCatching {
            withContext(Dispatchers.IO) {
                val vault = SidSessionVault.current(context)
                val cachedCookies = vault?.readCookies().orEmpty()
                if (cachedCookies.isNotBlank()) {
                    client.importSidPortalCookies(cachedCookies)
                }
                val reused = cachedCookies.isNotBlank() && runCatching { client.authenticateWithSso() }.getOrDefault(false)
                if (!reused) {
                    val username = manager.studentId.ifBlank { manager.username }
                    val password = manager.accountPassword
                    if (username.isBlank() || password.isNullOrEmpty()) {
                        throw IllegalStateException("当前账号没有保存教务密码，请先在设置里重新登录")
                    }
                    client.loginWithSidCredentials(username, password.toCharArray()).getOrThrow()
                    val cookies = client.exportSidPortalCookieHeader()
                    if (cookies.isNotBlank()) vault?.saveCookies(cookies)
                }
                client.fetchFullSnapshot(reminderPageSize = 30, announcementPageSize = 25)
            }
        }.onSuccess { snapshot = it }
            .onFailure { error = it.message ?: "教务消息加载失败" }
        loading = false
    }

    LaunchedEffect(Unit) { load() }

    LaunchedEffect(snapshot) {
        val data = snapshot ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "jwnotice",
            primary = "${data.reminders.size} 条",
            secondary = "提醒 · 公告 ${data.announcementTotal} 条"
        )
    }

    val openDetail: (JwAnnouncementItem) -> Unit = { item ->
        if (!loadingDetail) {
            loadingDetail = true
            error = null
            coroutineScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) { client.fetchAnnouncementDetail(item) }
                }.onSuccess { detail = it }
                    .onFailure { error = it.message ?: "公告正文加载失败" }
                loadingDetail = false
            }
        }
    }

    BackHandler(enabled = detail != null) { detail = null }

    if (detail != null) {
        JwNoticeDetailScreen(detail = detail!!, onBack = { detail = null })
        return
    }

    GlassPageScaffold(
        title = "教务消息",
        subtitle = "按调课、补课、停课、考试和公告分类",
        onBack = onBack,
        actions = {
            if (loading || loadingDetail) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新教务消息", onClick = {
                    coroutineScope.launch { load() }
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
            error?.let { JwErrorCard(it) }
            snapshot?.let { data ->
                SystemCompactSegmentedControl(
                    options = listOf("全部", "调课", "补课", "停课", "考试", "公告"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth()
                )
                if (tab == 5) {
                    JwSectionHeader("通知公告", data.announcementTotal)
                    if (data.announcements.isEmpty()) {
                        JwEmptyCard("当前没有教务通知公告。")
                    } else {
                        data.announcements.forEach { item ->
                            JwAnnouncementCard(item, onClick = { openDetail(item) })
                        }
                    }
                } else {
                    val category = when (tab) {
                        1 -> JwReminderCategory.RESCHEDULE
                        2 -> JwReminderCategory.MAKEUP
                        3 -> JwReminderCategory.CANCEL
                        4 -> JwReminderCategory.EXAM
                        else -> null
                    }
                    val reminders = data.reminders.filter { category == null || it.category == category }
                    JwSectionHeader(
                        if (category == null) "全部提醒" else jwReminderCategoryLabel(category),
                        reminders.size
                    )
                    if (reminders.isEmpty()) {
                        JwEmptyCard("该分类下暂无调停课提醒。")
                    } else {
                        reminders.forEach { reminder -> JwReminderCard(reminder) }
                    }
                }
            }
            Text(
                text = "数据来自 jwglxt.buct.edu.cn；校外通过 WebVPN 访问。提醒和公告均为只读，不会改动教务系统状态。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun JwNoticeDetailScreen(detail: JwAnnouncementDetail, onBack: () -> Unit) {
    GlassPageScaffold(
        title = "公告详情",
        subtitle = detail.publisher.ifBlank { "教务通知" },
        onBack = onBack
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = detail.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = listOf(detail.publishedAt, detail.viewCount).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassSurfaceColor(), RoundedCornerShape(22.dp))
                    .border(1.dp, glassBorderColor(), RoundedCornerShape(22.dp))
                    .padding(18.dp)
            ) {
                Text(
                    text = detail.plainText.ifBlank { "正文为空，请稍后刷新。" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 24.sp
                )
            }
        }
    }
}

@Composable
private fun JwSectionHeader(title: String, total: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = "$total 条",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun JwReminderCard(item: JwReminderItem) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.NotificationsActive,
                contentDescription = null,
                tint = Color(0xFFFF453A),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = jwReminderCategoryLabel(item.category),
                style = MaterialTheme.typography.labelMedium,
                color = Color(0xFFFF453A),
                modifier = Modifier
                    .background(Color(0xFFFF453A).copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
            Spacer(Modifier.weight(1f))
            if (item.createdAt.isNotBlank()) {
                Text(
                    text = item.createdAt,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = item.title.ifBlank { "教务提醒" },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (item.content.isNotBlank() && item.content.trim() != item.title.trim()) {
            Text(
                text = item.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 19.sp
            )
        }
    }
}

@Composable
private fun JwAnnouncementCard(item: JwAnnouncementItem, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.Campaign,
                contentDescription = null,
                tint = Color(0xFF0A84FF),
                modifier = Modifier.size(19.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
                text = item.publisher.ifBlank { "教务通知" },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            if (item.isPinned) {
                Text(
                    text = "置顶",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFF9F0A)
                )
            }
        }
        Text(
            text = item.title.ifBlank { "教务公告" },
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = item.publishedAt,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun JwEmptyCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), RoundedCornerShape(20.dp))
            .border(1.dp, glassBorderColor(), RoundedCornerShape(20.dp))
            .padding(16.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun JwErrorCard(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(20.dp))
            .padding(16.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
