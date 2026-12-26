package com.buct.course.ui.route

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.buct.course.toolbox.ToolboxModules
import com.buct.course.ui.screen.CampusNetScreen
import com.buct.course.ui.screen.CampusRunScreen
import com.buct.course.ui.screen.EcardScreen
import com.buct.course.ui.screen.FinanceScreen
import com.buct.course.ui.screen.HomeworkScreen
import com.buct.course.ui.screen.JwNoticeScreen
import com.buct.course.ui.screen.MailScreen
import com.buct.course.ui.screen.PortalScreen
import com.buct.course.ui.screen.ScsScreen
import com.buct.course.ui.screen.SjcxScreen
import com.buct.course.ui.screen.ToolboxComingSoonScreen
import com.buct.course.ui.screen.ToolboxHomeScreen
import com.buct.course.ui.screen.TyglScreen

/**
 * 工具箱是主 Tab 的第一格；「课程与抢课」作为其中一个入口保留，
 * 不再占用底栏。平台旧页面一律不引用。
 */
@Composable
fun ToolboxRoute() {
    var openModule by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = openModule != null) { openModule = null }
    val context = androidx.compose.ui.platform.LocalContext.current
    val sessions = com.buct.course.manager.UserManager.getInstance().sessionState
    val session by sessions.state.collectAsState()
    var ready by androidx.compose.runtime.remember(openModule, session.token) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(openModule, session.token) {
        val expected = session.token
        com.buct.course.utils.SessionRepair.onPageEntry(context, expected)
        ready = sessions.isCurrent(expected)
    }
    if (!ready) {
        com.buct.course.ui.system.SystemLoadingState(text = "正在更新登录状态…")
        return
    }
    when (val moduleId = openModule) {
        null -> ToolboxHomeScreen(onOpen = { openModule = it })
        ToolboxModules.COURSES -> CourseSectionRoute(onBack = { openModule = null })
        ToolboxModules.HOMEWORK -> HomeworkScreen(onBack = { openModule = null })
        ToolboxModules.CAMPUS_NET -> CampusNetScreen(onBack = { openModule = null })
        ToolboxModules.ECARD -> EcardScreen(onBack = { openModule = null })
        "jwnotice" -> JwNoticeScreen(onBack = { openModule = null })
        "finance" -> FinanceScreen(onBack = { openModule = null })
        "mail" -> MailScreen(onBack = { openModule = null })
        "portal" -> PortalScreen(onBack = { openModule = null })
        "scs" -> ScsScreen(onBack = { openModule = null })
        "sjcx" -> SjcxScreen(onBack = { openModule = null })
        "tygl" -> TyglScreen(onBack = { openModule = null })
        ToolboxModules.CAMPUS_RUN -> CampusRunScreen(onBack = { openModule = null })
        else -> {
            val module = ToolboxModules.byId(moduleId)
            if (module == null) {
                ToolboxHomeScreen(onOpen = { openModule = it })
            } else {
                ToolboxComingSoonScreen(module = module, onBack = { openModule = null })
            }
        }
    }
}
