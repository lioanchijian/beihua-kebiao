package com.buct.course.ui.route

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.buct.course.finance.FinanceCache
import com.buct.course.finance.FinanceClient
import com.buct.course.finance.FinanceCost
import com.buct.course.finance.FinanceIncome
import com.buct.course.finance.FinanceStudent
import com.buct.course.manager.UserManager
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
fun FinanceRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user = remember { UserManager.getInstance().apply { init(context) } }
    val userId = user.studentId.orEmpty().ifBlank { user.username.orEmpty() }

    val cached = remember(userId) { FinanceCache.load(context, userId) }
    var student by remember { mutableStateOf(cached?.student) }
    var income by remember { mutableStateOf(cached?.income.orEmpty()) }
    var cost by remember { mutableStateOf(cached?.cost.orEmpty()) }
    var loading by remember { mutableStateOf(cached == null) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedAt by remember { mutableLongStateOf(cached?.savedAt ?: 0L) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload, userId) {
        loading = true
        error = null
        // 财务平台目前只支持校园网直连；蜂窝流量下直接展示缓存，避免无意义的 WebVPN 重试。
        if (!com.buct.course.portal.NetworkMonitor.isWifiConnected(context)) {
            error = if (savedAt > 0L) {
                val time = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(java.util.Date(savedAt))
                "当前不在校园网，已显示 $time 的上次同步结果。连接校园网 Wi-Fi 后会自动更新。"
            } else {
                "财务数据需要校园网 Wi-Fi。请连接校园网后点右上角刷新。"
            }
            loading = false
            return@LaunchedEffect
        }
        FinanceClient.onDebug = { message ->
            android.util.Log.d("FinanceAuto", message)
            if (com.buct.course.BuildConfig.DEBUG) {
                runCatching {
                    java.io.File(context.filesDir, "finance_auto.log")
                        .appendText("$message\n")
                }
            }
        }
        // 校园网下每次进页/刷新都允许真正重试，不受上一次失败后的 8 秒节流影响。
        FinanceClient.resetLoginThrottle()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                if (userId.isBlank()) error("缺少学号，请先登录")
                runCatching { PortalSessionBootstrap.ensureFinance(userId).getOrThrow() }
                    .recoverCatching { cause ->
                        // WebVPN 票据/权限问题重登财务没有意义，直接交给页面显示，避免无限重试。
                        if (cause is com.buct.course.login.BuctWebVpnAuthRequiredException) throw cause
                        // TGC 过期时先静默续期根凭证，再重走 cwmh → cwcx 一跳，用户无感。
                        com.buct.one.data.sync.TheolSyncService.getInstance(context)
                            .renewSsoSession(force = true)
                        PortalSessionBootstrap.ensureFinance(userId).getOrThrow()
                    }
                    .getOrThrow()
                Triple(
                    FinanceClient.fetchStudent(),
                    FinanceClient.fetchIncome(userId),
                    FinanceClient.fetchCost(userId)
                )
            }
        }
        result.onSuccess {
            student = it.first
            income = it.second
            cost = it.third
            savedAt = System.currentTimeMillis()
            error = null
            FinanceCache.save(context, userId, it.first, it.second, it.third)
        }.onFailure { cause ->
            val detail = cause.message?.takeIf { it.isNotBlank() } ?: "财务同步失败"
            error = if (savedAt > 0L) {
                val time = java.text.SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(java.util.Date(savedAt))
                "更新失败：$detail。已显示 $time 的上次同步结果。"
            } else {
                "更新失败：$detail"
            }
        }
        loading = false
    }

    // 从流量切回校园网时自动重试，不用退出财务页。
    LaunchedEffect(Unit) {
        com.buct.course.portal.NetworkMonitor.changes.collect { reload++ }
    }

    val oweTotal = cost.sumOf { it.oweYuan }
    val incomeTotal = income.sumOf { it.actualYuan }
    val latestIncome = income.firstOrNull()
    GlassPageScaffold(
        title = "财务",
        subtitle = "收入 · 缴费 · 学籍",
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
            loading && student == null && income.isEmpty() && cost.isEmpty() -> SystemLoadingState(
                text = "正在读取财务数据",
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            error != null && student == null -> SystemEmptyState(
                title = "财务暂不可用",
                message = error.orEmpty(),
                modifier = Modifier.fillMaxSize().padding(padding)
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    SystemCard {
                        Text(
                            "学校已发放",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "¥" + format(incomeTotal),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            if (latestIncome != null) {
                                "共 ${income.size} 笔 · 最近：${latestIncome.year}-${latestIncome.month} ${latestIncome.item} ¥${format(latestIncome.actualYuan)}"
                            } else {
                                "暂无发放记录"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item {
                    SystemCard {
                        Text("学籍", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        student?.let { s ->
                            Text(s.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOf(s.studentId, s.college, s.major, s.clazz).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "状态：${s.status.ifBlank { "—" }}　欠费：¥" + format(oweTotal),
                                style = MaterialTheme.typography.bodySmall
                            )
                        } ?: Text("未获取到学籍信息", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (error != null) {
                    item {
                        SystemCard {
                            Text(
                                error.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
                item { SystemSectionHeader("收入（近 50 条）") }
                if (income.isEmpty()) {
                    item { Text("暂无收入记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(income.take(20)) { i ->
                        SystemCard {
                            Row(Modifier.fillMaxWidth()) {
                                Text("${i.year}-${i.month} ${i.item}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text("¥" + format(i.actualYuan), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            Text(
                                "项目金额 ¥${format(i.amountYuan)} · 税 ¥${format(i.taxYuan)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                item { SystemSectionHeader("缴费") }
                if (cost.isEmpty()) {
                    item { Text("暂无缴费记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else {
                    items(cost) { c ->
                        SystemCard {
                            Row(Modifier.fillMaxWidth()) {
                                Text("${c.period} ${c.itemName}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text("¥" + format(c.actualYuan), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            }
                            Text(
                                "应缴 ¥${format(c.shouldYuan)} · 减免 ¥${format(c.reduceYuan)} · 欠费 ¥${format(c.oweYuan)}",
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

private fun format(value: Double): String = String.format(Locale.CHINA, "%.2f", value)