package com.buct.course.announcement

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor

@Composable
fun AnnouncementHistoryScreen(
    onBack: () -> Unit
) {
    var announcements by remember { mutableStateOf<List<AnnouncementManager.Announcement>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var selectedAnnouncement by remember { mutableStateOf<AnnouncementManager.Announcement?>(null) }

    LaunchedEffect(Unit) {
        announcements = AnnouncementManager.fetchAllAnnouncements()
        isLoading = false
    }

    GlassPageScaffold(title = "公告历史", subtitle = "全部历史公告", onBack = onBack) { padding ->
        when {
            isLoading -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                SystemLoadingState(text = "正在加载公告…")
            }
            announcements.isEmpty() -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                SystemEmptyState(title = "暂无公告", message = "发布新公告后会显示在这里")
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(
                    start = PagePadding, end = PagePadding, top = 8.dp, bottom = 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(announcements, key = { it.id }) { ann ->
                    AnnouncementItem(ann) { selectedAnnouncement = ann }
                }
            }
        }
    }

    selectedAnnouncement?.let { ann ->
        AnnouncementDialog(
            announcement = ann,
            onDismiss = { selectedAnnouncement = null }
        )
    }
}

@Composable
fun AnnouncementItem(
    announcement: AnnouncementManager.Announcement,
    onClick: () -> Unit
) {
    val (primaryColor, secondaryColor, icon) = when (announcement.type) {
        "warning" -> Triple(Color(0xFFFF9800), Color(0xFFFFF3E0), Icons.Default.Warning)
        "important" -> Triple(Color(0xFFF44336), Color(0xFFFFEBEE), Icons.Default.Campaign)
        else -> Triple(Color(0xFF2196F3), Color(0xFFE3F2FD), Icons.Default.Info)
    }
    // 兼容旧 id 里的 YYYYMMDD 日期前缀，仅作展示，不是必填字段。
    val dateStr = try {
        val raw = announcement.id.substringBefore('_')
        if (raw.length == 8 && raw.all { it.isDigit() }) {
            "${raw.substring(0, 4)}-${raw.substring(4, 6)}-${raw.substring(6, 8)}"
        } else ""
    } catch (_: Exception) {
        ""
    }
    val preview = announcement.content
        .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), " ")
        .replace(Regex("[#>*`_~]+"), " ")
        .replace(Regex("\\s+"), " ").trim().take(80)
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(44.dp).clip(CircleShape).background(secondaryColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = primaryColor,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = announcement.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (preview.isNotEmpty()) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            if (dateStr.isNotEmpty()) {
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
