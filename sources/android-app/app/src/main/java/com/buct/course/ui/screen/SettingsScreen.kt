package com.buct.course.ui.screen

import com.buct.course.ui.theme.moduleEntrance

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.AssignmentInd
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ContentPasteSearch
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.ViewWeek
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.buct.course.ui.system.InsetGroupedRow
import com.buct.course.ui.system.InsetGroupedSection
import com.buct.course.ui.system.LiquidButton
import com.buct.course.ui.system.LiquidSwitch
import com.buct.course.ui.theme.NeuPrimary
import com.buct.course.ui.system.PagePadding
import com.buct.course.ui.system.SectionSpacing
import com.buct.course.ui.system.SystemCard
import com.buct.course.ui.system.SystemStatusBadge
import com.buct.course.ui.system.SystemTone
import com.buct.course.ui.system.SystemTopBar
import com.buct.course.ui.theme.SemanticDanger

@Composable
fun SettingsScreen(
    studentName: String,
    studentId: String,
    schoolName: String,
    currentVersion: String = "1.0.0",
    onSchoolSelect: () -> Unit,
    onCookieConfig: () -> Unit,
    onAccountManage: () -> Unit = {},
    savedAccountCount: Int = 0,
    onClearCache: () -> Unit,
    onCredits: () -> Unit,
    onCheckUpdate: () -> Unit = {},
    startupPageName: String = "课程",
    onStartupPageSelect: () -> Unit = {},
    onLogout: () -> Unit,
    onQuotaClick: () -> Unit = {},
    onRefreshCookieClick: () -> Unit = {},
    onWallpaperSelect: () -> Unit = {},
    wallpaperName: String = "",
    onFontSizeSelect: () -> Unit = {},
    fontSizeName: String = "标准",
    onBottomNavSelect: () -> Unit = {},
    bottomNavSummary: String = "",
    themeName: String = "跟随系统",
    onThemeSelect: () -> Unit = {},
    glassEffectEnabled: Boolean = true,
    onGlassEffectChange: (Boolean) -> Unit = {},
    isSuper: Boolean = false,
    quotaInfo: String = "",
    canRefreshCookie: Boolean = false,
    isRefreshingCookie: Boolean = false,
    academicSystemName: String = "",
    onAcademicSupport: () -> Unit = {},
    gradeAlertsEnabled: Boolean = false,
    onGradeAlertsChange: (Boolean) -> Unit = {},
    onlineSyncEnabled: Boolean = true,
    onOnlineSyncChange: (Boolean) -> Unit = {},
    analyticsEnabled: Boolean = true,
    onAnalyticsChange: (Boolean) -> Unit = {},
    feedbackUnread: Int = 0,
    onFeedbackClick: () -> Unit = {},
    widgetCount: Int = 0,
    onWidgetManage: () -> Unit = {},
    onFriendsClick: () -> Unit = {},
    onAnnouncementsClick: () -> Unit = {}
) {
    val scrollState = rememberScrollState()
    // 折叠进度随滚动偏移连续变化（约 96px 行程），全程跟手
    val headerCollapse by remember {
        derivedStateOf { (scrollState.value / 96f).coerceIn(0f, 1f) }
    }
    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            Box(Modifier.moduleEntrance(0)) {
            SystemTopBar(
                title = "设置",
                subtitle = "账号、外观与应用偏好",
                collapseFraction = headerCollapse
            )
            }
        }
    ) { padding ->
        // 内容延伸到玻璃顶栏下方，滚动时从顶栏底下穿过（padding 施加在滚动内容内部）
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(
                    start = PagePadding,
                    end = PagePadding,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = com.buct.course.ui.system.LocalAppOverlayBottomInset.current + 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(SectionSpacing)
        ) {
            SettingsHeader(
                name = studentName,
                studentId = studentId,
                school = schoolName,
                isSuper = isSuper,
                quotaInfo = quotaInfo,
                canRefreshCookie = canRefreshCookie,
                isRefreshingCookie = isRefreshingCookie,
                onQuotaClick = onQuotaClick,
                onRefreshCookieClick = onRefreshCookieClick
            )

            InsetGroupedSection(Modifier.moduleEntrance(1), header = "数据与同步") {
                SyncSettingsRows(onlineSyncEnabled, onOnlineSyncChange, gradeAlertsEnabled, onGradeAlertsChange)
            }

            InsetGroupedSection(Modifier.moduleEntrance(2), header = "账号与教务") {
                SettingsRow(
                    icon = Icons.Outlined.School,
                    iconTint = Color(0xFF0A84FF),
                    title = "学校选择",
                    subtitle = schoolName.ifBlank { "未选择学校" },
                    onClick = onSchoolSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.School,
                    iconTint = Color(0xFF18796B),
                    title = "教务支持与限制",
                    subtitle = academicSystemName.ifBlank { com.buct.course.academic.AcademicCapabilities.SUPPORTED_SYSTEMS },
                    onClick = onAcademicSupport
                )
                SettingsRow(
                    icon = Icons.Outlined.AssignmentInd,
                    iconTint = if (isSuper) Color(0xFF34C759) else Color(0xFF5E5CE6),
                    title = "配额 / 身份",
                    subtitle = if (isSuper) "超级用户 · 无限制" else quotaInfo.ifBlank { "普通用户" },
                    onClick = onQuotaClick
                )
                SettingsRow(
                    icon = Icons.Outlined.ManageAccounts,
                    iconTint = Color(0xFF32ADE6),
                    title = "账号管理",
                    subtitle = if (savedAccountCount > 0) {
                        "已保存 $savedAccountCount 个账号 · 可切换或删除"
                    } else {
                        "切换账号、删除已存密码与账号"
                    },
                    onClick = onAccountManage
                )
                SettingsRow(
                    icon = Icons.AutoMirrored.Outlined.Login,
                    iconTint = Color(0xFFFF9F0A),
                    title = "重新登录",
                    subtitle = "退出当前会话并返回登录页（保留已存密码）",
                    onClick = onCookieConfig,
                    showDivider = false
                )
            }

            InsetGroupedSection(Modifier.moduleEntrance(3), header = "外观") {
                SettingsRow(
                    icon = Icons.Outlined.Palette,
                    iconTint = MaterialTheme.colorScheme.primary,
                    title = "主题",
                    subtitle = themeName,
                    onClick = onThemeSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.Palette,
                    iconTint = Color(0xFFBF5AF2),
                    title = "背景",
                    subtitle = wallpaperName.ifBlank { "选择背景色或图片" },
                    onClick = onWallpaperSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.FormatSize,
                    iconTint = Color(0xFF0A84FF),
                    title = "字体大小",
                    subtitle = fontSizeName,
                    onClick = onFontSizeSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.ViewWeek,
                    iconTint = Color(0xFF30D158),
                    title = "底部导航",
                    subtitle = bottomNavSummary,
                    onClick = onBottomNavSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.Dashboard,
                    iconTint = Color(0xFFFF9F0A),
                    title = "桌面小组件",
                    subtitle = if (widgetCount == 0) {
                        "还没添加 · 点这里看怎么加"
                    } else {
                        "已添加 $widgetCount 个 · 可单独设置名称与账号"
                    },
                    onClick = onWidgetManage
                )
                InsetGroupedRow(
                    icon = Icons.Outlined.AutoAwesome,
                    iconTint = Color(0xFF5AC8FA),
                    title = "液态玻璃",
                    subtitle = if (glassEffectEnabled) {
                        "折射、色散与跟手形变"
                    } else {
                        "已关闭，改用不透明材质，更省电也更清晰"
                    },
                    showDivider = false,
                    trailing = {
                        LiquidSwitch(
                            checked = glassEffectEnabled,
                            onCheckedChange = onGlassEffectChange
                        )
                    }
                )
            }

            InsetGroupedSection(Modifier.moduleEntrance(3), header = "应用与支持") {
                InsetGroupedRow(
                    icon = Icons.Outlined.People,
                    iconTint = Color(0xFF34C759),
                    title = "好友",
                    subtitle = "用短号互加，互发消息和课表",
                    onClick = onFriendsClick
                )
                InsetGroupedRow(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    iconTint = Color(0xFF0A84FF),
                    title = "意见反馈",
                    subtitle = "匿名，直接和柳岸说",
                    onClick = onFeedbackClick,
                    trailing = {
                        if (feedbackUnread > 0) {
                            Text(
                                text = if (feedbackUnread > 99) "99+" else feedbackUnread.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onError,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .background(MaterialTheme.colorScheme.error, RoundedCornerShape(9.dp))
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
                SettingsRow(
                    icon = Icons.Outlined.Campaign,
                    iconTint = Color(0xFFFF9F0A),
                    title = "公告历史",
                    subtitle = "查看历史公告",
                    onClick = onAnnouncementsClick
                )
                SettingsRow(
                    icon = Icons.Outlined.Home,
                    iconTint = Color(0xFF5E5CE6),
                    title = "启动首屏",
                    subtitle = "$startupPageName · 下次启动时显示",
                    onClick = onStartupPageSelect
                )
                SettingsRow(
                    icon = Icons.Outlined.SystemUpdate,
                    iconTint = Color(0xFF34C759),
                    title = "检查更新",
                    subtitle = "v$currentVersion",
                    onClick = onCheckUpdate
                )
                SettingsRow(
                    icon = Icons.Outlined.FavoriteBorder,
                    iconTint = Color(0xFFFF375F),
                    title = "致谢与关于",
                    subtitle = "开源项目致谢与作者声明",
                    onClick = onCredits,
                    showDivider = false
                )
            }

            InsetGroupedSection(Modifier.moduleEntrance(3), header = "数据与安全") {
                InsetGroupedRow(
                    title = "匿名使用统计",
                    subtitle = "仅上报随机安装 ID、版本和日期，可随时关闭",
                    icon = Icons.Outlined.Info,
                    iconTint = Color(0xFF32ADE6),
                    showDivider = true,
                    trailing = {
                        LiquidSwitch(
                            checked = analyticsEnabled,
                            onCheckedChange = onAnalyticsChange
                        )
                    }
                )
                SettingsRow(
                    icon = Icons.Outlined.Delete,
                    iconTint = Color(0xFFFF9F0A),
                    title = "清除缓存",
                    subtitle = "释放本地存储空间",
                    onClick = onClearCache,
                    showDivider = false
                )
            }

            InsetGroupedSection(Modifier.moduleEntrance(3)) {
                InsetGroupedRow(
                    title = "退出登录",
                    icon = Icons.AutoMirrored.Filled.ExitToApp,
                    iconTint = SemanticDanger,
                    titleColor = SemanticDanger,
                    showDivider = false,
                    onClick = onLogout
                )
            }

            Text(
                text = "北化课表 · $currentVersion",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun SettingsHeader(
    name: String,
    studentId: String,
    school: String,
    isSuper: Boolean,
    quotaInfo: String,
    canRefreshCookie: Boolean,
    isRefreshingCookie: Boolean,
    onQuotaClick: () -> Unit,
    onRefreshCookieClick: () -> Unit
) {
    // 裸玻璃容器（不走 Surface，避免 elevation 阴影在半透色下泛白）
    val heroShape = RoundedCornerShape(24.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .moduleEntrance(1)
            .clip(heroShape)
            .background(com.buct.course.ui.system.glassSurfaceColor())
            .border(0.5.dp, com.buct.course.ui.system.glassBorderColor(), heroShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier.size(40.dp).background(
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape
                ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = name.take(1).ifBlank { "同" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = name.ifBlank { "同学" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = school.ifBlank { "未选择学校" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isSuper) {
                SystemStatusBadge(
                    text = "超级用户",
                    tone = SystemTone.Success
                )
            }
            if (quotaInfo.isNotBlank()) {
                SettingsActionButton(
                    text = if (isSuper) "无限制" else "配额 $quotaInfo",
                    onClick = onQuotaClick
                )
            }
            if (canRefreshCookie) {
                SettingsActionButton(
                    text = if (isRefreshingCookie) "更新中" else "更新 Cookie",
                    enabled = !isRefreshingCookie,
                    onClick = onRefreshCookieClick
                )
            }
        }
    }
}

/** 账号卡和设置页共用的小尺寸玻璃操作按钮。 */
@Composable
internal fun SettingsActionButton(
    text: String,
    tint: Color = NeuPrimary,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    LiquidButton(
        onClick = onClick,
        enabled = enabled,
        contentColor = tint,
        minHeight = 36.dp,
        horizontalPadding = 10.dp
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

/** 设置行：InsetGroupedRow + 彩色图标 chip + chevron。 */
@Composable
private fun SettingsRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String? = null,
    showDivider: Boolean = true,
    onClick: () -> Unit
) {
    InsetGroupedRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        iconTint = iconTint,
        showDivider = showDivider,
        onClick = onClick,
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    )
}

/** 整行只有一个开关语义，文字、轨道和滑块都触发同一回调。权限拒绝后始终以实际状态为准。 */
@Composable
internal fun SyncSettingsRows(
    online: Boolean,
    changeOnline: (Boolean) -> Unit,
    alerts: Boolean,
    changeAlerts: (Boolean) -> Unit
) {
    InsetGroupedRow(
        modifier = Modifier.testTag("sync-setting").toggleable(online, role = Role.Switch, onValueChange = changeOnline),
        icon = Icons.Outlined.SystemUpdate,
        iconTint = if (online) Color(0xFF34C759) else Color(0xFF8E8E93),
        title = "在线同步",
        subtitleMaxLines = Int.MAX_VALUE,
        subtitle = if (online) "打开课表和成绩时自动更新，保留自定义课程"
            else "仅使用本地数据，开启后可同步教务数据",
        trailing = {
            Box(Modifier.clearAndSetSemantics {}) { LiquidSwitch(online, changeOnline) }
        }
    )
    InsetGroupedRow(
        modifier = Modifier.testTag("alerts-setting").toggleable(alerts, role = Role.Switch, onValueChange = changeAlerts),
        icon = Icons.Outlined.Assignment,
        iconTint = Color(0xFF3976E6),
        title = "新成绩提醒",
        subtitleMaxLines = Int.MAX_VALUE,
        subtitle = if (!online) "在线同步关闭时暂停检查"
            else "首次同步不提醒，之后约每 30 分钟检查一次。点击通知查看成绩",
        showDivider = false,
        trailing = {
            Box(Modifier.clearAndSetSemantics {}) { LiquidSwitch(alerts, changeAlerts) }
        }
    )
}
