package com.buct.course.ui.route

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.FitnessCenter
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MeetingRoom
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Wifi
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.buct.course.ecard.EcardClient
import com.buct.course.finance.FinanceClient
import com.buct.course.manager.StartupPage
import com.buct.course.manager.UserManager
import com.buct.course.meol.MeolClient
import com.buct.course.portal.CampusNetClient
import com.buct.course.portal.CampusNetInfo
import com.buct.course.portal.PortalSessionBootstrap
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemIconButton
import com.buct.course.ui.system.SystemSectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private data class DashboardSummary(
    val ecardBalance: Double? = null,
    val campusNet: CampusNetInfo? = null,
    val campusNetError: String? = null,
    val financeIncome: Double? = null,
    val financeOwe: Double? = null,
    val financeError: String? = null,
    val meolHomeworks: Int? = null,
    val meolCourses: Int? = null,
    val meolError: String? = null,
    val bootstrap: PortalSessionBootstrap.BootstrapResult? = null
)

private fun loadDashboard(userId: String): DashboardSummary {
    val bootstrap = PortalSessionBootstrap.ensureAll(userId)
    var result = DashboardSummary(bootstrap = bootstrap)

    runCatching {
        if (userId.isBlank() || !EcardClient.hasSession()) null
        else EcardClient.fetchAccount(userId).balanceYuan
    }.onSuccess {
        result = result.copy(ecardBalance = it)
    }

    runCatching {
        if (userId.isBlank()) error("缺少学号")
        if (!CampusNetClient.hasSession() && !CampusNetClient.login(userId)) error("校园网免密登录未通过")
        CampusNetClient.fetchInfo() ?: error("未获取到校园网信息")
    }.onSuccess {
        result = result.copy(campusNet = it)
    }.onFailure {
        result = result.copy(campusNetError = it.message ?: "校园网不可用")
    }

    runCatching {
        if (userId.isBlank()) error("缺少学号")
        PortalSessionBootstrap.ensureFinance(userId).getOrThrow()
        val income = FinanceClient.fetchIncome(userId).firstOrNull()?.actualYuan
        val owe = FinanceClient.fetchCost(userId).sumOf { it.oweYuan }
        income to owe
    }.onSuccess {
        result = result.copy(financeIncome = it.first, financeOwe = it.second)
    }.onFailure {
        result = result.copy(financeError = it.message ?: "财务不可用")
    }

    runCatching {
        PortalSessionBootstrap.ensureMeol().getOrThrow()
        MeolClient.fetchHomeworks().size to MeolClient.fetchCourses().size
    }.onSuccess {
        result = result.copy(meolHomeworks = it.first, meolCourses = it.second)
    }.onFailure {
        result = result.copy(meolError = it.message ?: "北化在线不可用")
    }

    return result
}

/**
 * 工作台：一次统一认证登录后，把校园卡、校园网、财务、北化在线等校园服务
 * 收在一屏。模块入口沿用现有通道；尚未接入的服务显示为“待接入”，避免点了没反应。
 */
@Composable
fun ToolboxRoute(onSwitchPage: (StartupPage) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val user = remember { UserManager.getInstance().apply { init(context) } }
    val accountKey = user.currentAccountKey
    val userId = user.studentId.orEmpty().ifBlank { user.username.orEmpty() }
    val settings = remember {
        com.buct.course.manager.ScheduleSettingsManager.getInstance().apply { init(context) }
    }
    val currentWeek = remember { settings.calculateCurrentWeek() }

    var page by rememberSaveable { mutableStateOf("") }
    var summary by remember { mutableStateOf(DashboardSummary()) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(reload, accountKey) {
        loading = true
        summary = withContext(Dispatchers.IO) { loadDashboard(userId) }
        loading = false
    }

    BackHandler(enabled = page.isNotEmpty()) { page = "" }

    when (page) {
        "ecard" -> { EcardRoute(onBack = { page = "" }); return }
        "campusnet" -> { CampusNetRoute(onBack = { page = "" }); return }
        "finance" -> { FinanceRoute(onBack = { page = "" }); return }
        "meol" -> { MeolRoute(onBack = { page = "" }); return }
        "courses" -> { Box(Modifier.fillMaxSize()) { CourseSectionRoute() }; return }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PagePadding, end = PagePadding, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "工具箱",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = user.studentName?.takeIf { it.isNotBlank() }?.let { "$it · 一次登录" } ?: "一次登录 · 校园服务",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SystemIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = "刷新工作台",
                onClick = { scope.launch { reload++ } }
            )
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = PagePadding, end = PagePadding, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(span = { GridItemSpan(4) }) {
                SystemCard(contentPadding = PaddingValues(16.dp)) {
                    Text(
                        text = "欢迎回来",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = user.studentName?.takeIf { it.isNotBlank() } ?: "北化同学",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (loading) {
                            "正在用统一认证会话连接各校园系统…"
                        } else {
                            "第 $currentWeek 教学周 · " +
                                if (summary.bootstrap?.allOk == true) "统一认证会话已就绪" else "部分系统需单独授权"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item(span = { GridItemSpan(2) }) {
                DashCard(
                    title = "校园卡",
                    subtitle = summary.ecardBalance?.let { "余额 ¥${format(it)}" } ?: "余额 · 消费流水",
                    icon = Icons.Outlined.CreditCard,
                    modifier = Modifier.heightIn(min = 132.dp)
                ) { page = "ecard" }
            }
            item(span = { GridItemSpan(2) }) {
                DashCard(
                    title = "校园网",
                    subtitle = summary.campusNet?.let {
                        if (!it.online) "当前不在校园网 · 点开查看"
                        else "余额 ¥${format(it.balanceYuan)} · 剩 ${formatBytes(it.remainBytes)}"
                    } ?: (summary.campusNetError ?: "余额 · 流量 · 缴费"),
                    icon = Icons.Outlined.Wifi,
                    modifier = Modifier.heightIn(min = 132.dp),
                    warn = summary.campusNetError != null
                ) { page = "campusnet" }
            }

            item(span = { GridItemSpan(4) }) {
                DashCard(
                    title = "北化在线",
                    subtitle = when {
                        summary.meolHomeworks != null -> "待交作业 ${summary.meolHomeworks} · 在修课程 ${summary.meolCourses ?: 0}"
                        summary.meolError != null -> summary.meolError.orEmpty()
                        else -> "作业 · 在线测试 · 课程资料"
                    },
                    icon = Icons.Outlined.MenuBook,
                    modifier = Modifier.heightIn(min = 112.dp),
                    warn = summary.meolError != null
                ) { page = "meol" }
            }

            item(span = { GridItemSpan(4) }) {
                DashCard(
                    title = "财务",
                    subtitle = summary.financeError
                        ?: summary.financeIncome?.let {
                            "最近收入 ¥${format(it)} · 欠费 ¥${format(summary.financeOwe ?: 0.0)}"
                        }
                        ?: "收入 · 缴费 · 学籍",
                    icon = Icons.Outlined.AccountBalance,
                    modifier = Modifier.heightIn(min = 112.dp),
                    warn = summary.financeError != null
                ) { page = "finance" }
            }

            item(span = { GridItemSpan(2) }) {
                QuickCard("空闲教室", "按教室查空档", Icons.Outlined.MeetingRoom) {
                    val day = ((java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7) + 1
                    com.buct.course.EmptyClassroomActivity.launch(context, "", currentWeek, day, 1)
                }
            }
            item(span = { GridItemSpan(2) }) {

                QuickCard("课程与抢课", "选课 · 队列抢课", Icons.Outlined.MenuBook) {
                    page = "courses"
                }
            }

            item(span = { GridItemSpan(4) }) {
                Spacer(Modifier.height(4.dp))
                SystemSectionHeader("校园服务")
            }
            moduleEntries.forEach { module ->
                item(span = { GridItemSpan(2) }) {
                    QuickCard(module.title, module.subtitle, module.icon) {
                        module.open(context)
                    }
                }
            }        }
    }
}

private data class ModuleEntry(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val open: (android.content.Context) -> Unit
)

private val moduleEntries = listOf(
    ModuleEntry("第二课堂", "五育综测", Icons.Outlined.School) {
        com.buct.course.ScsActivity.launch(it)
    },
    ModuleEntry("实践教学", "实验与讲座", Icons.Outlined.Science) {
        com.buct.course.SjcxActivity.launch(it)
    },
    ModuleEntry("体测体育", "体测与阳光跑", Icons.Outlined.FitnessCenter) {
        com.buct.course.TyglActivity.launch(it)
    },
    ModuleEntry("校园邮箱", "收发与附件", Icons.Outlined.MailOutline) {
        com.buct.course.MailActivity.launch(it)
    },
    ModuleEntry("校内资讯", "通知与图书", Icons.Outlined.School) {
        com.buct.course.PortalActivity.launchNews(it)
    },
    ModuleEntry("教务消息", "调停课与公告", Icons.Outlined.MenuBook) {
        com.buct.course.JwNoticeActivity.launch(it)
    }
)

@Composable
private fun DashCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    warn: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    SystemCard(
        modifier = modifier,
        onClick = if (enabled) onClick else null,
        contentPadding = PaddingValues(14.dp)
    ) {
        androidx.compose.material3.Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis

        )
    }
}

@Composable
private fun QuickCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    DashCard(
        title = title,
        subtitle = subtitle,
        icon = icon,
        modifier = Modifier.heightIn(min = 112.dp),
        onClick = onClick
    )
}

private fun format(value: Double): String = String.format(Locale.CHINA, "%.2f", value)

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val gb = bytes / 1024.0 / 1024.0 / 1024.0
    return if (gb >= 1) String.format(Locale.CHINA, "%.1fG", gb)
    else String.format(Locale.CHINA, "%.0fM", bytes / 1024.0 / 1024.0)
}
