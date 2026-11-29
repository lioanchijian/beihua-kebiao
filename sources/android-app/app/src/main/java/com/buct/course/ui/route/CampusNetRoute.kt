package com.buct.course.ui.route

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.buct.course.manager.UserManager
import com.buct.course.portal.CampusNetClient
import com.buct.course.portal.CampusNetInfo
import com.buct.course.portal.CampusNetPayment
import com.buct.course.portal.CampusNetSettlement
import com.buct.course.portal.PortalSessionBootstrap
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemEmptyState
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.SystemLoadingState
import com.buct.course.ui.system.SystemSectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun CampusNetRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user = remember { UserManager.getInstance().apply { init(context) } }
    val userId = user.studentId.orEmpty().ifBlank { user.username.orEmpty() }

    var info by remember { mutableStateOf<CampusNetInfo?>(null) }
    var payments by remember { mutableStateOf<List<CampusNetPayment>>(emptyList()) }
    var settlements by remember { mutableStateOf<List<CampusNetSettlement>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload, userId) {
        loading = true
        error = null
        val result = withContext(Dispatchers.IO) {
            runCatching {
                if (userId.isBlank()) error("缺少学号，请先登录")
                PortalSessionBootstrap.ensureCampusNet(userId).getOrThrow()
                val current = CampusNetClient.fetchInfo()
                    ?: error("未获取到校园网信息；校外访问可能需要 WebVPN")
                Triple(current, CampusNetClient.fetchPayments(), CampusNetClient.fetchSettlements())
            }
        }
        result.onSuccess {
            info = it.first
            payments = it.second
            settlements = it.third
        }.onFailure {
            error = it.message ?: "校园网加载失败"
        }
        loading = false
    }

    GlassPageScaffold(
        title = "校园网",
        subtitle = "余额 · 流量 · 缴费与月度账单",
        onBack = onBack,
        actions = {
            SystemIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = "刷新",
                onClick = { scope.launch { reload++ } }
            )
        }
    ) { padding ->
        when {
            loading && info == null -> SystemLoadingState(
                text = "正在读取校园网信息",
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            error != null && info == null -> SystemEmptyState(
                title = "校园网暂不可用",
                message = error.orEmpty(),
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = PagePadding,
                    end = PagePadding,
                    top = 8.dp,
                    bottom = 32.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    SystemCard {
                        Text("账户", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            info?.realName?.ifBlank { info?.userName.orEmpty() }.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            Metric("余额", "¥" + formatYuan(info?.balanceYuan ?: 0.0))
                            Metric("电子钱包", "¥" + formatYuan(info?.walletYuan ?: 0.0))
                            Metric("在线设备", (info?.onlineDevices ?: 0).toString())
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            Metric("本月已用", formatBytes(info?.usedBytes ?: 0))
                            Metric("剩余流量", formatBytes(info?.remainBytes ?: 0))
                        }
                        if (info != null) {
                            Text(
                                if (info!!.online) "当前在线 · ${info!!.onlineIp}" else "当前未在线",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (error != null) {
                    item {
                        Text(
                            error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                item { SystemSectionHeader("缴费记录") }
                if (payments.isEmpty()) {
                    item { Text("暂无缴费记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(payments.take(12)) { p ->
                        SystemCard {
                            Row(Modifier.fillMaxWidth()) {
                                Text(p.time, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text("¥" + formatYuan(p.amountYuan), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            Text(p.method, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                item { SystemSectionHeader("月度结算") }
                if (settlements.isEmpty()) {
                    item { Text("暂无月度结算", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(settlements.take(12)) { s ->
                        SystemCard {
                            Row(Modifier.fillMaxWidth()) {
                                Text(s.month, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text("¥" + formatYuan(s.feeYuan), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            Text(
                                listOf(s.trafficText, s.durationText).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

private fun formatYuan(value: Double): String = String.format(Locale.CHINA, "%.2f", value)

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val gb = bytes / 1024.0 / 1024.0 / 1024.0
    return if (gb >= 1) String.format(Locale.CHINA, "%.2f GB", gb)
    else String.format(Locale.CHINA, "%.0f MB", bytes / 1024.0 / 1024.0)
}