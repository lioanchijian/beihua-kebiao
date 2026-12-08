package com.buct.course.toolbox

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DirectionsRun
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

enum class ToolboxModuleState {
    READY,
    REWRITING
}

data class ToolboxModule(
    val id: String,
    val title: String,
    val subtitle: String,
    val group: String,
    val icon: ImageVector,
    val iconTint: Color,
    val state: ToolboxModuleState = ToolboxModuleState.REWRITING
)

/**
 * 工具箱目录。只描述“有哪些入口”，不引用任何旧平台页面或数据类。
 * READY 的模块由 toolbox 包内自己的原生实现承接；REWRITING 的模块不打开旧平台代码，也不套网页壳。
 */
object ToolboxModules {

    const val COURSES = "courses"
    const val HOMEWORK = "homework"
    const val CAMPUS_NET = "campusnet"
    const val ECARD = "ecard"
    const val CAMPUS_RUN = "campusrun"

    val all: List<ToolboxModule> = listOf(
        ToolboxModule(
            id = COURSES,
            title = "课程与抢课",
            subtitle = "选课、课程表与抢课工作台",
            group = "学习",
            icon = Icons.Outlined.MenuBook,
            iconTint = Color(0xFF0A84FF),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = HOMEWORK,
            title = "作业与测验",
            subtitle = "北化在线待交、测验与本地任务",
            group = "学习",
            icon = Icons.Outlined.Assignment,
            iconTint = Color(0xFFFF9F0A),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = CAMPUS_NET,
            title = "校园网",
            subtitle = "在线状态、本次/累计流量与网费",
            group = "校园服务",
            icon = Icons.Outlined.Wifi,
            iconTint = Color(0xFF34C759),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = ECARD,
            title = "校园卡",
            subtitle = "余额、消费流水与卡片状态",
            group = "校园服务",
            icon = Icons.Outlined.CreditCard,
            iconTint = Color(0xFFFF9F0A),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "finance",
            title = "财务",
            subtitle = "学费、住宿费与缴费记录",
            group = "校园服务",
            icon = Icons.Outlined.AccountBalanceWallet,
            iconTint = Color(0xFF30B0C7),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "jwnotice",
            title = "教务消息",
            subtitle = "调停课提醒与教务通知",
            group = "校园服务",
            icon = Icons.Outlined.Campaign,
            iconTint = Color(0xFFFF453A),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "mail",
            title = "校内邮箱",
            subtitle = "收件箱、正文与附件",
            group = "校园服务",
            icon = Icons.Outlined.MailOutline,
            iconTint = Color(0xFF5856D6),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "portal",
            title = "信息门户",
            subtitle = "校历、图书借阅与校内资讯",
            group = "校园服务",
            icon = Icons.Outlined.Language,
            iconTint = Color(0xFF007AFF),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "scs",
            title = "第二课堂",
            subtitle = "活动、学分与成绩单",
            group = "成长",
            icon = Icons.Outlined.EmojiEvents,
            iconTint = Color(0xFFFFCC00),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "sjcx",
            title = "实践",
            subtitle = "实践项目与学分认定",
            group = "成长",
            icon = Icons.Outlined.Assignment,
            iconTint = Color(0xFFAF52DE),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = "tygl",
            title = "体育",
            subtitle = "体测、课程与锻炼记录",
            group = "运动",
            icon = Icons.Outlined.SportsSoccer,
            iconTint = Color(0xFF34C759),
            state = ToolboxModuleState.READY
        ),
        ToolboxModule(
            id = CAMPUS_RUN,
            title = "校园跑",
            subtitle = "原生 GPS 阳光跑，支持同学多账号",
            group = "运动",
            icon = Icons.Outlined.DirectionsRun,
            iconTint = Color(0xFFFF6B35),
            state = ToolboxModuleState.READY
        )
    )

    fun byId(id: String): ToolboxModule? = all.firstOrNull { it.id == id }

    fun groups(): List<Pair<String, List<ToolboxModule>>> =
        all.groupBy { it.group }.map { (group, modules) -> group to modules }
}
