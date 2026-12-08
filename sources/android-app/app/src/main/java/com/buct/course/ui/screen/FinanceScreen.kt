package com.buct.course.ui.screen

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.ReceiptLong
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.finance.FinanceCache
import com.buct.course.toolbox.finance.FinanceClient
import com.buct.course.toolbox.finance.FinanceCost
import com.buct.course.toolbox.finance.FinanceIncome
import com.buct.course.toolbox.finance.FinanceStudent
import com.buct.course.toolbox.toolboxMoney
import com.buct.course.toolbox.jwnotice.JwNoticeClient
import com.buct.course.toolbox.withToolboxSso
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class FinanceData(
    val student: FinanceStudent?,
    val income: List<FinanceIncome>,
    val cost: List<FinanceCost>
)

/**
 * 财务查询原生页：学籍、学费/住宿费、奖助补贴。
 *
 * 走 cwmh → cwcx 的官方查询链；校外由 BuctWebVpn 自动换票。
 * 只读，不发起缴费，也不修改任何财务数据。
 */
@Composable
fun FinanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val manager = remember { UserManager.getInstance().apply { init(context) } }
    val scope = rememberCoroutineScope()
    val userId = remember {
        manager.studentId.ifBlank { manager.username }
    }
    var data by remember { mutableStateOf<FinanceData?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var cacheTime by remember { mutableStateOf(0L) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    suspend fun load() {
        if (userId.isBlank()) {
            error = "当前账号没有学号"
            return
        }
        loading = true
        error = null
        val cache = FinanceCache.load(context, userId)
        if (cache != null) {
            data = FinanceData(cache.student, cache.income, cache.cost)
            cacheTime = cache.savedAt
        }
        runCatching {
            val jw = JwNoticeClient()
            withToolboxSso(
                context = context,
                username = manager.studentId.ifBlank { manager.username },
                password = manager.accountPassword,
                importCookies = jw::importSidPortalCookies,
                authenticateWithSso = jw::authenticateWithSso,
                loginWithSidCredentials = jw::loginWithSidCredentials,
                exportCookies = jw::exportSidPortalCookieHeader
            ) {
                val cookies = SidSessionVault.current(context)?.readCookies().orEmpty()
                if (cookies.isBlank()) throw IllegalStateException("未建立统一认证会话")
                FinanceClient.loginWithCookieHeader(cookies, userId)
                val student = FinanceClient.fetchStudent()
                val income = FinanceClient.fetchIncome(userId, page = 1, limit = 80)
                val cost = FinanceClient.fetchCost(userId, page = 1, limit = 80)
                FinanceData(student, income, cost)
            }
        }.onSuccess { fresh ->
            data = fresh
            cacheTime = System.currentTimeMillis()
            FinanceCache.save(context, userId, fresh.student, fresh.income, fresh.cost)
        }.onFailure { failure ->
            error = failure.message ?: "财务数据加载失败"
        }
        loading = false
    }

    LaunchedEffect(userId) { load() }

    LaunchedEffect(data) {
        val current = data ?: return@LaunchedEffect
        val owe = current.cost.sumOf { it.oweYuan }
        val should = current.cost.sumOf { it.shouldYuan }
        ToolboxPreviewStore.put(
            context = context,
            accountKey = manager.currentAccountKey,
            moduleId = "finance",
            primary = "¥${toolboxMoney(owe)}",
            secondary = "欠缴 · 应缴 ¥${toolboxMoney(should)}"
        )
    }

    GlassPageScaffold(
        title = "财务",
        subtitle = "交费与奖助发放分开查看",
        onBack = onBack,
        actions = {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                SystemIconButton(Icons.Filled.Refresh, "刷新财务", onClick = {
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
                if (loading) ToolboxLoadingCard("正在登录财务并读取数据…")
                else ToolboxEmptyCard("暂无财务数据。请点右上角刷新重试。")
            } else {
                current.student?.let { FinanceStudentCard(it) }
                FinanceSummaryCard(current.cost, current.income)
                SystemCompactSegmentedControl(
                    options = listOf("交费", "发放"),
                    selectedIndex = tab,
                    onSelect = { tab = it },
                    modifier = Modifier.fillMaxWidth()
                )
                if (tab == 0) {
                    FinanceCostSection(current.cost)
                } else {
                    FinanceIncomeSection(current.income)
                }
                if (cacheTime > 0L) {
                    Text(
                        text = "数据时间 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(cacheTime)) +
                            "；财务平台只读查询，不会发起缴费或修改记录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun FinanceStudentCard(student: FinanceStudent) {
    ToolboxCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.AccountBalanceWallet,
                contentDescription = null,
                tint = Color(0xFF30B0C7),
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.size(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = student.name.ifBlank { "财务学籍" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = listOf(student.college, student.major, student.clazz)
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        ToolboxInfoRow("学号", student.studentId.ifBlank { "—" })
        ToolboxInfoRow("状态", student.status.ifBlank { "—" })
        if (student.bankAccount.isNotBlank()) {
            ToolboxInfoRow("银行卡", student.bankAccount)
        }
    }
}

@Composable
private fun FinanceSummaryCard(cost: List<FinanceCost>, income: List<FinanceIncome>) {
    val should = cost.sumOf { it.shouldYuan }
    val actual = cost.sumOf { it.actualYuan }
    val owe = cost.sumOf { it.oweYuan }
    val incomeActual = income.sumOf { it.actualYuan }
    ToolboxCard {
        Text(
            text = "费用概览",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FinanceMetric("应缴", should, Color(0xFF0A84FF), Modifier.weight(1f))
            FinanceMetric("实缴", actual, Color(0xFF34C759), Modifier.weight(1f))
            FinanceMetric("欠缴", owe, if (owe > 0.0) Color(0xFFFF453A) else Color(0xFF34C759), Modifier.weight(1f))
        }
        if (incomeActual > 0.0) {
            ToolboxInfoRow("奖助补贴实发", String.format(Locale.CHINA, "¥ %.2f", incomeActual), Color(0xFF34C759))
        }
    }
}

@Composable
private fun FinanceMetric(label: String, value: Double, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = String.format(Locale.CHINA, "¥%.2f", value),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = color
        )
    }
}

@Composable
private fun FinanceCostSection(cost: List<FinanceCost>) {
    ToolboxSectionTitle("学费与住宿费", "${cost.size} 条")
    if (cost.isEmpty()) {
        ToolboxEmptyCard("暂无缴费记录。")
        return
    }
    cost.forEach { item ->
        ToolboxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.ReceiptLong,
                    contentDescription = null,
                    tint = Color(0xFF0A84FF),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = item.itemName.ifBlank { "收费项目" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.weight(1f))
                ToolboxBadge(item.period.ifBlank { "—" }, Color(0xFF0A84FF))
            }
            ToolboxInfoRow(
                "应缴 / 实缴",
                String.format(Locale.CHINA, "¥%.2f / ¥%.2f", item.shouldYuan, item.actualYuan)
            )
            if (item.reduceYuan > 0.0) {
                ToolboxInfoRow("减免", String.format(Locale.CHINA, "¥%.2f", item.reduceYuan), Color(0xFF34C759))
            }
            ToolboxInfoRow(
                "欠缴",
                String.format(Locale.CHINA, "¥%.2f", item.oweYuan),
                if (item.oweYuan > 0.0) Color(0xFFFF453A) else Color(0xFF34C759)
            )
        }
    }
}

@Composable
private fun FinanceIncomeSection(income: List<FinanceIncome>) {
    ToolboxSectionTitle("奖助补贴", "${income.size} 条")
    if (income.isEmpty()) {
        ToolboxEmptyCard("暂无奖助补贴发放记录。")
        return
    }
    income.forEach { item ->
        ToolboxCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.Payments,
                    contentDescription = null,
                    tint = Color(0xFF34C759),
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = item.item.ifBlank { "发放项目" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = String.format(Locale.CHINA, "+¥%.2f", item.actualYuan),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF34C759)
                )
            }
            ToolboxInfoRow("发放期间", listOf(item.year, item.month).filter { it.isNotBlank() }.joinToString("-").ifBlank { "—" })
            if (item.taxYuan > 0.0) {
                ToolboxInfoRow("税额", String.format(Locale.CHINA, "¥%.2f", item.taxYuan))
            }
            ToolboxInfoRow("录入日期", item.inputDate.ifBlank { "—" })
        }
    }
}
