package com.buct.course.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.campusnet.CampusNetParser
import com.buct.course.toolbox.campusnet.CampusNetRepository
import com.buct.course.toolbox.campusnet.CampusNetStatus
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 校园网只读页：只查询 tree.buct.edu.cn 的在线状态与流量，不修改网络、不保存密码。
 * 数据按当前 AccountScope 落盘，不读取 campus/default。
 */
@Composable
fun CampusNetScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val repository = remember(context) { CampusNetRepository(context) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(repository.cached()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val refresh: () -> Unit = {
        if (!loading) {
            scope.launch {
                loading = true
                error = null
                repository.refresh()
                    .onSuccess { status = it }
                    .onFailure { error = it.message ?: "校园网查询失败" }
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LaunchedEffect(status) {
        val value = status ?: return@LaunchedEffect
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "campusnet",
            primary = if (value.online) "在线" else "未在线",
            secondary = "累计 ${CampusNetParser.formatTraffic(value.monthBytes)}"
        )
    }

    GlassPageScaffold(
        title = "校园网",
        subtitle = "在线状态与实时流量",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(
                    icon = Icons.Default.Refresh,
                    contentDescription = "刷新校园网状态",
                    onClick = refresh
                )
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
            CampusNetStatusCard(status, loading, error != null)
            error?.let { CampusNetErrorCard(it) }
            status?.let { CampusNetDetailCard(it) }
            Text(
                text = "数据来自 tree.buct.edu.cn 的只读接口；校外或未连接校园网时只能查看上次缓存。此页面不会修改网络状态。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun CampusNetStatusCard(status: CampusNetStatus?, loading: Boolean, failed: Boolean) {
    val online = status?.online == true
    val accent = if (online) Color(0xFF34C759) else Color(0xFF8E8E93)
    val shape = RoundedCornerShape(26.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .background(accent, CircleShape)
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    text = when {
                        status == null -> when {
                            loading -> "正在查询"
                            failed -> "查询失败"
                            else -> "等待查询"
                        }
                        status.online -> "已在线"
                        else -> "未在线"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                Icon(
                    imageVector = Icons.Outlined.Wifi,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = status?.username?.takeIf { it.isNotBlank() } ?: "未获取到校园网账号",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = status?.onlineIp?.takeIf { it.isNotBlank() } ?: "未获取到出口 IP",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            status?.note?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = accent
                )
            }
        }
    }
}

@Composable
private fun CampusNetDetailCard(status: CampusNetStatus) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(glassSurfaceColor(), shape)
            .border(1.dp, glassBorderColor(), shape)
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CampusNetInfoRow(
                "本次流量",
                if (status.sessionBytes > 0L) CampusNetParser.formatTraffic(status.sessionBytes) else "—"
            )
            CampusNetInfoRow(
                "累计流量",
                if (status.monthBytes > 0L) CampusNetParser.formatTraffic(status.monthBytes) else "—"
            )
            CampusNetInfoRow(
                "剩余流量",
                if (status.remainBytes > 0L) CampusNetParser.formatTraffic(status.remainBytes) else "—"
            )
            CampusNetInfoRow("在线时长", CampusNetParser.formatDuration(status.durationSeconds))
            CampusNetInfoRow("产品余额", CampusNetParser.formatMoney(status.balanceYuan))
            CampusNetInfoRow("电子钱包", CampusNetParser.formatMoney(status.walletYuan))
            CampusNetInfoRow("在线设备", "${status.onlineDeviceTotal} 台")
            val product = listOf(status.productsName, status.billingName)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (product.isNotBlank()) {
                CampusNetInfoRow("套餐", product)
            }
            if (status.capturedAtMillis > 0L) {
                val time = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                    .format(Date(status.capturedAtMillis))
                CampusNetInfoRow("查询时间", time)
            }
        }
    }
}

@Composable
private fun CampusNetInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun CampusNetErrorCard(message: String) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, shape)
            .padding(16.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
