package com.buct.course.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.ToolboxPreviewStore
import com.buct.course.toolbox.finance.FinanceCache
import com.buct.course.toolbox.finance.FinanceClient
import com.buct.course.toolbox.finance.FinanceCost
import com.buct.course.toolbox.finance.FinanceIncome
import com.buct.course.toolbox.finance.FinanceStudent
import com.buct.course.toolbox.toolboxMoney
import com.buct.course.ui.system.GlassPageScaffold
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCompactSegmentedControl
import com.buct.course.ui.system.SystemIconButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    var data by remember { mutableStateOf<FinanceCache.Snapshot?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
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
            data = cache
        }
        if (!com.buct.course.manager.SyncSettings.enabled(context)) {
            loading = false
            error = "在线同步已关闭，仅展示本地记录"
            return
        }
        runCatching { FinanceClient.refresh(context, userId) }.onSuccess { fresh ->
            data = fresh
        }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            error = when {
                com.buct.course.login.BuctWebVpn.isDirectNetworkFailure(failure) ->
                    "暂时无法连接财务系统，请检查网络及学校 WebVPN 后重试"
                failure is javax.net.ssl.SSLException -> "财务系统安全连接失败，请稍后重试"
                else -> failure.message ?: "财务数据加载失败"
            }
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
                FinanceRecords(current, tab, { tab = it }, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FinanceTimestamp(cacheTime: Long) {
    if (cacheTime > 0L) Text(
        "更新于 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(cacheTime)) +
            " · 仅供查询，无法缴费或修改记录",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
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
internal fun FinanceRecords(
    current: FinanceCache.Snapshot,
    tab: Int,
    onTabChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val income = current.income
    var search by remember { mutableStateOf("") }
    val visible = remember(income, search) {
        val query = search.trim()
        income.filter { it.matchesSearch(query) }.sortedWith(
            compareByDescending<FinanceIncome> { it.year.toIntOrNull() }
                .thenByDescending { it.month.toIntOrNull() }.thenByDescending { it.inputDate }
        )
    }
    val groups = remember(visible) { visible.groupBy { it.period } }
    LazyColumn(
        modifier = modifier.fillMaxWidth().testTag("income-list"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        current.student?.let { student -> item { FinanceStudentCard(student) } }
        item { FinanceSummaryCard(current.cost, income) }
        item {
            SystemCompactSegmentedControl(
                options = listOf("交费", "发放"),
                selectedIndex = tab,
                onSelect = onTabChange,
                modifier = Modifier.fillMaxWidth().testTag("finance-tabs")
            )
        }
        if (tab == 0) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    FinanceCostSection(current.cost)
                    FinanceTimestamp(current.savedAt)
                }
            }
            return@LazyColumn
        }
        if (income.isEmpty()) {
            item { ToolboxEmptyCard("暂无发放记录。") }
            return@LazyColumn
        }
        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth().testTag("income-search"),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                placeholder = { Text("搜索发放项目、部门或月份") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = if (search.isBlank()) null else ({
                    IconButton(onClick = { search = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                })
            )
        }
        item {
            ToolboxSectionTitle("发放明细", "${visible.size} 笔 · 实发 ¥${toolboxMoney(visible.sumOf { it.actualYuan })}")
            FinanceTimestamp(current.savedAt)
        }
        if (visible.isEmpty()) item { ToolboxEmptyCard("没有匹配的发放记录，请换个关键词。") }
        groups.forEach { (period, rows) ->
            item { ToolboxSectionTitle(period, "${rows.size} 笔") }
            items(rows) { row -> FinanceIncomeCard(row) }
        }
    }
}

@Composable
private fun FinanceIncomeCard(row: FinanceIncome) {
    var expanded by remember(row) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val title = row.title
    ToolboxCard(
        Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(onClickLabel = if (expanded) "收起发放明细" else "展开发放明细") { expanded = !expanded }
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text("¥${toolboxMoney(row.actualYuan)}", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (row.actualYuan < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val caption = listOfNotNull(
                row.item.takeIf { it.isNotBlank() && it != title && !it.equals("null", true) },
                row.inputDate.takeIf { it.isNotBlank() }?.let { "录入 $it" }
            )
            Text(caption.joinToString(" · ").ifBlank { "发放详情" }, Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = muted)
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = muted)
        }
        if (expanded) {
            androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (row.project.isNotBlank() && row.project != title && row.project != row.item)
                ToolboxInfoRow("项目名称", row.project)
            if (row.department.isNotBlank()) ToolboxInfoRow("发放部门", row.department)
            if (row.note.isNotBlank() && row.note != title && row.note != row.project)
                ToolboxInfoRow("备注", row.note)
            ToolboxInfoRow("应发金额", "¥${toolboxMoney(row.amountYuan)}")
            ToolboxInfoRow("税额", "¥${toolboxMoney(row.taxYuan)}")
            ToolboxInfoRow("实发金额", "¥${toolboxMoney(row.actualYuan)}")
            if (row.voucherDate.isNotBlank()) ToolboxInfoRow("凭证日期", row.voucherDate)
            if (row.serialNo.isNotBlank() && !row.serialNo.equals("null", true)) ToolboxInfoRow("流水号", row.serialNo)
            if (row.bankAccount.isNotBlank() && !row.bankAccount.equals("null", true))
                ToolboxInfoRow("银行卡", row.bankAccount)
        }
    }
}
