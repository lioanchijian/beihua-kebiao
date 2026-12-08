package com.buct.course.toolbox

import android.content.Context
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.UserManager
import com.buct.course.toolbox.campusnet.CampusNetParser
import com.buct.course.toolbox.campusnet.CampusNetRepository
import com.buct.course.toolbox.ecard.EcardClient
import com.buct.course.toolbox.ecard.EcardStore
import com.buct.course.toolbox.finance.FinanceCache
import com.buct.course.toolbox.finance.FinanceClient
import com.buct.course.toolbox.homework.HomeworkRepository
import com.buct.course.toolbox.homework.HomeworkStore
import com.buct.course.toolbox.homework.isExpired
import com.buct.course.toolbox.homework.isFinished
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.homework.semesterStartMillis
import com.buct.course.toolbox.jwnotice.JwNoticeClient
import com.buct.course.toolbox.mail.MailClient
import com.buct.course.toolbox.portal.PortalClient
import com.buct.course.toolbox.run.CampusRunClient
import com.buct.course.toolbox.run.CampusRunStore
import com.buct.course.toolbox.scs.ScsClient
import com.buct.course.toolbox.scs.previousTermScore
import com.buct.course.toolbox.scs.summaryTermLabel
import com.buct.course.toolbox.sjcx.SjcxClient
import com.buct.course.toolbox.tygl.HongQingTingClient
import com.buct.course.toolbox.tygl.TyglClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 工具箱首页“不点进去也能刷新”的协调器。
 *
 * 每个模块都是独立的 async 任务，单模块有独立超时；一个模块失败或卡住不会取消其他模块。
 * 只刷新已在本机有摘要的模块，避免第一次点刷新就把所有统一认证入口同时打开。
 */
object ToolboxPreviewRefresher {

    data class ModuleResult(val moduleId: String, val success: Boolean)

    private data class ModuleSpec(
        val id: String,
        val timeoutMs: Long,
        val load: suspend (Context, UserManager) -> ToolboxPreview?
    )

    private val optionalModules = listOf(
        "jwnotice", "mail", "portal", "scs", "sjcx", "tygl", "campusrun"
    )

    suspend fun refreshAll(
        context: Context,
        user: UserManager,
        moduleIds: Collection<String>? = null,
        onStart: (String) -> Unit = {},
        onResult: (String, ToolboxPreview?) -> Unit = { _, _ -> }
    ): List<ModuleResult> = supervisorScope {
        val accountKey = user.currentAccountKey.ifBlank { user.currentAccountStorageKey }
        val ids = if (moduleIds != null) {
            moduleIds.toList()
        } else {
            buildList {
                add(ToolboxModules.HOMEWORK)
                add(ToolboxModules.CAMPUS_NET)
                add(ToolboxModules.ECARD)
                add("finance")
                optionalModules.forEach(::add)
            }
        }

        val specs = ids.mapNotNull { id -> moduleSpec(id) }
        specs.map { spec ->
            async(Dispatchers.IO) {
                withContext(Dispatchers.Main.immediate) { onStart(spec.id) }
                val preview = try {
                    withTimeoutOrNull(spec.timeoutMs) { spec.load(context, user) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                if (preview != null) {
                    ToolboxPreviewStore.put(
                        context = context,
                        accountKey = accountKey,
                        moduleId = spec.id,
                        primary = preview.primary,
                        secondary = preview.secondary
                    )
                }
                withContext(Dispatchers.Main.immediate) { onResult(spec.id, preview) }
                ModuleResult(spec.id, preview != null)
            }
        }.awaitAll()
    }

    private fun moduleSpec(id: String): ModuleSpec? = when (id) {
        ToolboxModules.HOMEWORK -> ModuleSpec(id, 45_000L, ::refreshHomework)
        ToolboxModules.CAMPUS_NET -> ModuleSpec(id, 15_000L, ::refreshCampusNet)
        ToolboxModules.ECARD -> ModuleSpec(id, 25_000L, ::refreshEcard)
        "finance" -> ModuleSpec(id, 30_000L, ::refreshFinance)
        "jwnotice" -> ModuleSpec(id, 25_000L, ::refreshJwNotice)
        "mail" -> ModuleSpec(id, 25_000L, ::refreshMail)
        "portal" -> ModuleSpec(id, 30_000L, ::refreshPortal)
        "scs" -> ModuleSpec(id, 35_000L, ::refreshScs)
        "sjcx" -> ModuleSpec(id, 35_000L, ::refreshSjcx)
        "tygl" -> ModuleSpec(id, 35_000L, ::refreshTygl)
        "campusrun" -> ModuleSpec(id, 20_000L, ::refreshCampusRun)
        else -> null
    }

    private suspend fun refreshHomework(context: Context, user: UserManager): ToolboxPreview? {
        val store = HomeworkStore(context, user.currentAccountStorageKey)
        val repo = HomeworkRepository(
            context = context,
            store = store,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword
        )
        repo.refresh().getOrThrow()

        val now = System.currentTimeMillis()
        val snapshot = store.readSnapshot()
        val tasks = store.readTasks()
        val muted = store.readMutedCourses()
        val start = semesterStartMillis(now)
        val pendingHomeworks = snapshot.homeworks.filter {
            it.isRelevant(start) && !it.isFinished() && !it.isExpired(now) && !muted.contains(it.courseName.trim())
        }
        val pendingTests = snapshot.tests.filter {
            it.isRelevant(start) && !it.isFinished() && !it.isExpired(now) && !muted.contains(it.courseName.trim())
        }
        val local = tasks.count { !it.completed && !muted.contains(it.courseName.trim()) }
        val pending = pendingHomeworks.size + pendingTests.size + local
        return ToolboxPreview(
            primary = "$pending 项",
            secondary = "待交 · 作业 ${pendingHomeworks.size} · 测验 ${pendingTests.size}"
        )
    }

    private suspend fun refreshCampusNet(context: Context, user: UserManager): ToolboxPreview {
        val status = CampusNetRepository(context).refresh().getOrThrow()
        return ToolboxPreview(
            primary = if (status.online) "在线" else "未在线",
            secondary = "累计 ${CampusNetParser.formatTraffic(status.monthBytes)}"
        )
    }

    private suspend fun refreshEcard(context: Context, user: UserManager): ToolboxPreview {
        val accountKey = user.currentAccountKey.ifBlank { user.currentAccountStorageKey }
        val idserial = user.studentId.ifBlank { user.username }
        if (idserial.isBlank()) throw IOException("当前账号没有学号")

        var account = runCatching {
            EcardStore.readSession(context, accountKey)?.let { stored ->
                EcardClient.restoreSession(stored.cookie, stored.publicKey)
                EcardClient.fetchAccount(stored.idserial).also {
                    EcardStore.saveSession(context, accountKey, stored.idserial)
                }
            }
        }.getOrNull()

        if (account == null) {
            EcardStore.clearSession(context, accountKey)
            val password = EcardStore.rememberedPassword(context, accountKey)
            val idCard = EcardStore.rememberedIdCard(context, accountKey)
            EcardClient.clearSession()
            when {
                !password.isNullOrEmpty() -> EcardClient.login(idserial, password.toCharArray())
                !idCard.isNullOrBlank() -> {
                    if (!EcardClient.loginWithIdCard(idserial, idCard)) {
                        throw IOException("校园卡登录失败")
                    }
                }
                else -> throw IOException("没有保存校园卡查询密码")
            }
            account = EcardClient.fetchAccount(idserial)
            EcardStore.saveSession(context, accountKey, idserial)
        }

        return ToolboxPreview(
            primary = "¥${toolboxMoney(account.balanceYuan)}",
            secondary = "余额 · ${account.statusLabel}"
        )
    }

    private suspend fun refreshFinance(context: Context, user: UserManager): ToolboxPreview {
        val userId = user.studentId.ifBlank { user.username }
        if (userId.isBlank()) throw IOException("当前账号没有学号")
        val jw = JwNoticeClient()
        val fresh = withToolboxSso(
            context = context,
            username = userId,
            password = user.accountPassword,
            importCookies = jw::importSidPortalCookies,
            authenticateWithSso = jw::authenticateWithSso,
            loginWithSidCredentials = jw::loginWithSidCredentials,
            exportCookies = jw::exportSidPortalCookieHeader
        ) {
            val cookies = SidSessionVault.current(context)?.readCookies().orEmpty()
            if (cookies.isBlank()) throw IOException("未建立统一认证会话")
            FinanceClient.loginWithCookieHeader(cookies, userId)
            val student = FinanceClient.fetchStudent()
            val income = FinanceClient.fetchIncome(userId, page = 1, limit = 80)
            val cost = FinanceClient.fetchCost(userId, page = 1, limit = 80)
            FinanceCache.save(context, userId, student, income, cost)
            Triple(student, income, cost)
        }
        val owe = fresh.third.sumOf { it.oweYuan }
        val should = fresh.third.sumOf { it.shouldYuan }
        return ToolboxPreview(
            primary = "¥${toolboxMoney(owe)}",
            secondary = "欠缴 · 应缴 ¥${toolboxMoney(should)}"
        )
    }

    private suspend fun refreshJwNotice(context: Context, user: UserManager): ToolboxPreview {
        val client = JwNoticeClient()
        val snapshot = withToolboxSso(
            context = context,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            client.fetchFullSnapshot()
        }
        return ToolboxPreview(
            primary = "${snapshot.reminders.size} 条",
            secondary = "提醒 · 公告 ${snapshot.announcementTotal} 条"
        )
    }

    private suspend fun refreshMail(context: Context, user: UserManager): ToolboxPreview {
        val client = MailClient()
        val snapshot = withToolboxSso(
            context = context,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            client.fetchFullSnapshot(pageSize = 30)
        }
        return ToolboxPreview(
            primary = "${snapshot.unreadTotal} 封",
            secondary = "未读 · 收件箱 ${snapshot.inboxTotal} 封"
        )
    }

    private suspend fun refreshPortal(context: Context, user: UserManager): ToolboxPreview {
        val client = PortalClient()
        val result = withToolboxSso(
            context = context,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            val calendar = runCatching { client.fetchCalendarSnapshot(today) }.getOrNull()
            val library = runCatching { client.fetchBorrowedBooks() }.getOrNull()
            if (calendar == null && library == null) throw IOException("信息门户数据加载失败")
            calendar to library
        }
        val week = result.first?.currentTeachingWeek
        return ToolboxPreview(
            primary = if (week != null) "第 $week 周" else "校历",
            secondary = if (week != null) {
                "教学周 · 在借 ${result.second?.totalCount ?: 0} 本"
            } else {
                "校历 · 在借 ${result.second?.totalCount ?: 0} 本"
            }
        )
    }

    private suspend fun refreshScs(context: Context, user: UserManager): ToolboxPreview {
        val client = ScsClient()
        val snapshot = withToolboxSso(
            context = context,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            client.fetchFullSnapshot()
        }
        val term = snapshot.previousTermScore()
            ?: throw IOException("第二课堂暂无上学期成绩")
        return ToolboxPreview(
            primary = toolboxNumber(term.totalScore, digits = 1),
            secondary = "上学期 · ${term.summaryTermLabel()}"
        )
    }

    private suspend fun refreshSjcx(context: Context, user: UserManager): ToolboxPreview {
        val client = SjcxClient()
        val snapshot = withToolboxSso(
            context = context,
            username = user.studentId.ifBlank { user.username },
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            client.fetchFullSnapshot()
        }
        return ToolboxPreview(
            primary = toolboxNumber(snapshot.totalCredit, digits = 1),
            secondary = "学分 · 报告 ${snapshot.reports.size} 份"
        )
    }

    private suspend fun refreshTygl(context: Context, user: UserManager): ToolboxPreview {
        val studentId = user.studentId.ifBlank { user.username }
        val client = TyglClient()
        val snapshot = withToolboxSso(
            context = context,
            username = studentId,
            password = user.accountPassword,
            importCookies = client::importSidPortalCookies,
            authenticateWithSso = client::authenticateWithSso,
            loginWithSidCredentials = client::loginWithSidCredentials,
            exportCookies = client::exportSidPortalCookieHeader
        ) {
            client.fetchFullSnapshot()
        }
        val fitness = snapshot.fitnessRecords.firstOrNull() ?: throw IOException("暂无体测记录")
        val fitnessScore = fitness.totalScore ?: fitness.totalScoreText.toDoubleOrNull()
        val hong = runCatching { HongQingTingClient().fetchSummary(studentId) }.getOrNull()
        return ToolboxPreview(
            primary = toolboxNumber(fitnessScore, digits = 1),
            secondary = "体测 · 阳光跑 ${toolboxNumber(hong?.score, digits = 1)} 分"
        )
    }

    private suspend fun refreshCampusRun(context: Context, user: UserManager): ToolboxPreview {
        val store = CampusRunStore(context)
        val appStudentNo = user.studentId.ifBlank { user.username }
        val account = store.accounts().firstOrNull { it.studentNo == store.selectedStudentNo() }
            ?: store.accounts().firstOrNull { it.studentNo == appStudentNo }
            ?: store.accounts().firstOrNull()
            ?: throw IOException("尚未绑定校园跑账号")
        val snapshot = CampusRunClient().fetchRecords(account)
        val target = store.targetFor(account.studentNo, snapshot.termLabel)
        return ToolboxPreview(
            primary = "${snapshot.currentCount} 次",
            secondary = "本学期 · 目标 $target 次"
        )
    }
}
