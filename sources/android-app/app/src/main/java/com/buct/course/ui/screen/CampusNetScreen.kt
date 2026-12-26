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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.toolbox.campusnet.CampusNetParser
import com.buct.course.toolbox.campusnet.CampusNetRepository
import com.buct.course.toolbox.campusnet.CampusNetStatus
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.glassBorderColor
import com.buct.course.ui.system.glassSurfaceColor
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
    val repository = remember(context) { CampusNetRepository(context) }
    val sessions = remember { com.buct.course.manager.UserManager.getInstance().sessionState }
    val session by sessions.state.collectAsState()
    val online = com.buct.course.manager.SyncSettings.enabled(context)
    var status by remember { mutableStateOf(repository.cached()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableStateOf(0) }
    var loginVisible by remember { mutableStateOf(false) }
    var preferService by remember { mutableStateOf(false) }
    val refresh = { revision += 1 }
    if (loginVisible && online) {
        CampusSelfServiceLoginDialog(onDismiss = { loginVisible = false }, onLoggedIn = {
            loginVisible = false
            preferService = true
            refresh()
        })
    }
    androidx.compose.runtime.DisposableEffect(context) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) = refresh()
            override fun onLost(network: android.net.Network) = refresh()
        }
        cm?.registerDefaultNetworkCallback(callback)
        onDispose { cm?.unregisterNetworkCallback(callback) }
    }
    LaunchedEffect(revision, online, session.token) {
        val expected = session.token
        // 换网或登录态过期后先等一次续期结束，再用新的 token 查询；避免拿到旧身份的结果。
        if (online) com.buct.course.utils.SessionRepair.onPageEntry(context, expected)
        if (!sessions.isCurrent(expected)) return@LaunchedEffect
        loading = true
        error = null
        val service = preferService
        preferService = false
        repository.refresh(preferService = service)
            .onSuccess { status = it }
            .onFailure { failure ->
                error = failure.message ?: "校园网查询失败"
                // 未登录自服务时直接拉起原生登录框，不必再手动点按钮。
                if (failure is com.buct.course.toolbox.campusnet.CampusSelfService.LoginRequired && online) {
                    loginVisible = true
                }
            }
        loading = false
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
            if (online && !loading) {
                androidx.compose.material3.OutlinedButton(
                    modifier = Modifier.fillMaxWidth(), onClick = { loginVisible = true }
                ) { Text("登录校园网自服务 · 支持校外查询") }
            }
            status?.let { CampusNetDetailCard(it) }
            Text(
                text = "校内查询本机认证状态。校外通过学校 WebVPN 登录自服务，查询本人账号用量；在线设备数包括其他已登录设备。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

@Composable
private fun CampusNetStatusCard(status: CampusNetStatus?, loading: Boolean, failed: Boolean) {
    val online = status?.online == true && !loading && !failed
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
                        loading || failed -> "上次核验记录"
                        status.selfService -> "本人账号用量"
                        status.online -> "本机已在线"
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
            if (status != null) {
                CampusNetInfoRow("校园网账号", status.username)
                CampusNetInfoRow("数据来源", if (status.selfService) "学校自服务 · WebVPN" else "本机 Wi-Fi 认证")
                if (status.onlineIp.isNotBlank()) Text(
                    status.onlineIp, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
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
            if (!status.selfService) {
                CampusNetInfoRow("本次流量", if (status.sessionBytes > 0L) CampusNetParser.formatTraffic(status.sessionBytes) else "—")
                CampusNetInfoRow("剩余流量", if (status.remainBytes > 0L) CampusNetParser.formatTraffic(status.remainBytes) else "—")
            }
            CampusNetInfoRow("累计流量", status.trafficText.ifBlank {
                if (status.selfService) "—" else CampusNetParser.formatTraffic(status.monthBytes)
            })
            CampusNetInfoRow("在线时长", status.durationText.ifBlank {
                if (status.selfService) "—" else CampusNetParser.formatDuration(status.durationSeconds)
            })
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
