package com.buct.course

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.buct.course.academic.AcademicStudyReader
import com.buct.course.login.BuctWebVpn
import com.buct.course.login.SidSessionVault
import com.buct.course.manager.UserManager
import com.buct.course.network.*
import com.buct.course.schedule.ScheduleJson
import com.buct.course.toolbox.ToolboxPreviewRefresher
import com.buct.course.toolbox.finance.FinanceClient
import com.buct.course.toolbox.homework.HomeworkRepository
import com.buct.course.toolbox.homework.HomeworkStore
import com.buct.course.toolbox.homework.TheolCourseRepository
import com.buct.course.toolbox.homework.courseCards
import com.buct.course.toolbox.homework.isRelevant
import com.buct.course.toolbox.homework.scheduledLessons
import com.buct.course.toolbox.homework.withSession
import com.buct.course.toolbox.theol.TheolClient
import com.buct.course.ui.route.GradesLogic
import com.buct.course.utils.CourseParser
import com.buct.course.utils.SessionRepair
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** 仅在已由用户登录的独立 verify 包显式传入 live=true 时运行。无凭据参数，不打印个人数据。 */
class BuctLiveReadOnlyTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context get() = runner.targetContext
    private val user get() = UserManager.getInstance()
    private val school get() = requireNotNull(user.currentSchool)
    private val api get() = CourseApiClient.getInstance()

    @Before fun requireLoggedInVerify() {
        assumeTrue(BuildConfig.BUILD_TYPE == "verify" && InstrumentationRegistry.getArguments().getString("live") == "true")
        user.init(context)
        api.init(context)
        check(user.isLoggedIn && user.hasSavedCookie() && !user.isDemoMode && school.id == "buct") { "请先登录独立验证包" }
    }

    private fun report(line: String) = runner.sendStatus(2, Bundle().apply { putString("stream", "\n$line\n") })

    private fun checkRead(name: String, block: suspend () -> String) {
        try {
            val result = runBlocking { withTimeout(120_000) { block() } }
            report("$name $result")
        } catch (e: Exception) {
            // 服务端异常可能带票据、学号或业务内容，不能直接输出异常文本。
            val reason = e.javaClass.simpleName
            val frames = e.stackTrace.filter { it.className.startsWith("com.buct.course.") }
            val cause = generateSequence<Throwable>(e) { it.cause }.take(6).last()
            val category = when (cause.message) {
                "登录状态已变更，请重新查询" -> "session"
                "请求已取消或账号已切换", "账号已切换", "WebVPN 请求目标或账号已变更" -> "owner"
                "WebVPN 请求已失效" -> "gateway"
                "Canceled", "请求已取消" -> "cancelled"
                "财务发放明细不完整，已保留本地数据" -> "pagination"
                else -> "other"
            }
            report("failure category=$category")
            for (frame in frames.take(5)) report("failure stage=${frame.fileName}:${frame.lineNumber} type=${cause.javaClass.simpleName}")
            val status = (e as? SessionExpiredException)?.statusCode
            throw AssertionError("$name $reason " + (status ?: ""))
        }
    }

    /** 只使用验证包自己的缓存，核对同名不同课堂的作业与课程详情归属。 */
    @Test fun homework() = checkRead("homework") {
        val account = user.currentAccountStorageKey
        val name = user.studentId.ifBlank { user.username }
        val store = HomeworkStore(context, account)
        val repository = HomeworkRepository(context, store, name, user.accountPassword)
        val result = repository.refresh().getOrThrow()
        val current = result.homeworks.filter { it.isRelevant() }
        check(current.map { it.lid to it.hwtid }.distinct().size == current.size)
        check(store.readSnapshot() == result)
        report("homework unbuilt=${result.unbuiltLids.size} complete=${result.completedLids.size} incomplete=${result.incompleteSources}")
        val duplicates = current.groupBy { it.courseName }.filterValues { items -> items.map { it.lid }.distinct().size > 1 }
        report("homework scanned=${result.courseCount} partial=${result.failedCourseCount} term=${current.size} tests=${result.tests.count { it.isRelevant() }}")
        val scheduled = scheduledLessons(context, account).filter { it.name in duplicates }
        val local = store.readSnapshot().courseCards(scheduled)
        var refreshed = false
        check(repository.refresh(reuseFresh = true, onProgress = { refreshed = true }).getOrThrow() == result && !refreshed)
        report("homework freshCache=true")
        if (scheduled.isNotEmpty()) {
            val cards = TheolCourseRepository(context, name, user.accountPassword).load(scheduled, reuseFresh = true).getOrThrow()
            check(cards.isNotEmpty())
            // 单独读取学校列表，避免“总览和详情都来自同一份缓存”掩盖漏作业。
            val direct = TheolClient()
            val remote = direct.withSession(context, name, user.accountPassword) {
                cards.flatMap { it.classrooms }.distinctBy { it.lid }.associate { course ->
                    val items = direct.fetchSingleCatalogCourseHomeworksFast(course) { error("partial") }
                    course.lid to items.filter { it.isRelevant() }.map { it.hwtid }.toSet()
                }
            }
            for (card in cards) {
                val cached = local.single { it.scheduleName == card.scheduleName }
                val groups = duplicates.getValue(card.scheduleName).groupBy { it.lid }
                val teachers = groups.keys.map { result.courseTeachers[it].orEmpty() }
                check(teachers.none { it.isBlank() })
                var verified = 0
                for ((lid, items) in groups) {
                    val room = checkNotNull(card.forClassroom(lid))
                    check(room.classrooms.single().teacher == result.courseTeachers[lid])
                    check(room.homeworks.all { it.lid == lid } && room.tests.all { it.lid == lid })
                    check(room.resourcePages.all { it.lid == lid })
                    val found = room.homeworks.filter { it.isRelevant() }.map { it.hwtid }.toSet()
                    val offline = checkNotNull(cached.forClassroom(lid))
                    check(offline.cachedOnly && offline.classrooms.single().teacher == room.classrooms.single().teacher)
                    check(offline.homeworks.filter { it.isRelevant() }.map { it.hwtid }.toSet() == found)
                    check(found == items.map { it.hwtid }.toSet() && remote[lid] == found)
                    verified += found.size
                }
                report("homework classrooms=${groups.size} teachers=${teachers.distinct().size} verified=$verified sizes=${groups.values.map { it.size }.sorted().joinToString("+")} partial=${card.error.isNotBlank()}")
                report("homework directAndCachedAgree=true")
            }
        }
        "sameNameGroups=${duplicates.size} combined=${duplicates.values.sumOf { it.size }} matched=${scheduled.size}"
    }

    @Test fun study() = checkRead("study") {
        val term = AcademicStudyReader.calendarTerm().id
        val schedule = academicSchedule(school, term)
        checkNotNull(ScheduleJson.parse(schedule))
        report("schedule readable")
        val grades = academicBody { api.fetchGrades(school, term, it) }
        check(GradesLogic.validGradePayload(grades))
        report("grades readable")
        val portal = SidSessionVault.current(context)?.readCookies().orEmpty()
        "CAS session present=" + portal.contains("SOURCEID_TGC=")
    }

    /** 每个本科分类只读取首页和一个课程组，不调用选课、退课或队列。 */
    @Test fun courseDetails() = checkRead("courseDetails") {
        val query = BuctCourseQueries(school, user.sessionState.token)
        val html = query.index()
        val index = CourseParser.parseCourseParams(html)
        val tabs = BuctCourseCatalog.tabs(html, index)
        check(tabs.isNotEmpty())
        var checked = 0
        for ((position, tab) in tabs.withIndex()) {
            val display = query.display(index, tab)
            val rows = query.page(index, tab, display, 1, 10)
            check(rows.all { tab.matches(it) && it.catalogTabName == tab.title })
            report("details tab=$position firstPage=${rows.size}")
            val sample = rows.firstOrNull() ?: continue
            val group = rows.filter { it.courseId == sample.courseId }
            val classes = query.details(index, tab, group)
            check(classes.isNotEmpty() && classes.all { tab.matches(it) && it.catalogTabName == tab.title })
            val first = classes.first()
            val readable = listOf(first.teacher, first.time, first.location).count { !it.isNullOrBlank() && it != "--" }
            report("details tab=$position classes=${classes.size}/${group.size} fields=$readable " +
                "rooms=${first.location.lines().size} capacity=${first.capacity > 0} viewOnly=${first.viewOnlyReason() != null}")
            checked++
        }
        check(checked > 0) { "当前未公布可查询课程" }
        report("school categories match=" + (tabs.map { it.title } == listOf("主修课程", "素质教育课", "网络课程")))
        "readable=$checked tabs=${tabs.size}"
    }

    @Test fun classrooms() = checkRead("classrooms") {
        val term = AcademicStudyReader.calendarTerm().id
        for (period in listOf(1, 5, 10)) {
            val rooms = EmptyClassroomApi.load(school, term, 12, 3, period, 2)
            report("period=$period rooms=${rooms.size} second=${rooms.count { it.building.startsWith("二教") }}")
        }
        "complete"
    }

    /** 检查没有二教结果的时段，分清服务端没有返回、已被预约及本地漏筛。 */
    @Test fun evening() = checkRead("evening") {
        val (year, term) = school.parseSemester(AcademicStudyReader.calendarTerm().id)
        for (day in listOf(3, 4)) {
            val rows = academicRows { page ->
                academicBody { api.fetchEmptyClassrooms(school, year, term, 2, 12, day, 10, page, it) }
            }
            val second = (0 until rows.length()).map { rows.getJSONObject(it) }.filter {
                Regex("二教|第二教学楼|教二").containsMatchIn(it.optString("cdmc") + " " + it.optString("jxlmc"))
            }
            val free = second.count { it.optString("sfybyy") != "1" && it.optString("cdmc").isNotBlank() }
            val parsed = EmptyClassroomApi.parse(rows).count { it.building.startsWith("二教") }
            report("day=$day rows=${rows.length()} second=${second.size} free=$free parsed=$parsed")
            check(free == parsed)
        }
        "complete"
    }

    @Test fun pageEntry() = checkRead("pageEntry") {
        val before = user.sessionState.token
        val old = user.savedCookie
        check(user.canAutoRelogin())
        SessionRepair.onPageEntry(context, before)
        val after = user.sessionState.token
        check(before != after && before.accountStorageKey == after.accountStorageKey)
        val html = academicBody { api.validateCookie(school, it) }
        check(html.isNotBlank() && !user.sessionState.state.value.expired)
        SessionRepair.onPageEntry(context, after)
        check(user.sessionState.isCurrent(after))
        "new session validated; cookie changed=${old != user.savedCookie}; second entry reused"
    }

    @Test fun networkService() = checkRead("networkService") {
        val service = com.buct.course.toolbox.campusnet.CampusNetRepository(context)
        val value = service.refresh(preferService = true).getOrThrow()
        check(value.selfService && service.cached() == value)
        check(com.buct.course.toolbox.campusnet.CampusNetParser.belongsTo(value.username, user.studentId, user.username))
        "verified"
    }

    /** 原生登录页与验证码图片能经 WebVPN 取到；不提交账号密码。 */
    @Test fun networkServiceLoginPage() = checkRead("networkServiceLoginPage") {
        val page = try {
            com.buct.course.toolbox.campusnet.CampusSelfService.beginLogin()
        } catch (e: com.buct.course.toolbox.campusnet.CampusSelfService.AlreadyLoggedIn) {
            report("native login: session already active")
            val value = com.buct.course.toolbox.campusnet.CampusNetRepository(context)
                .refresh(preferService = true).getOrThrow()
            check(value.selfService)
            return@checkRead "session active"
        } catch (e: Exception) {
            report("native login page: " + (e.message ?: e.javaClass.simpleName).take(60))
            throw e
        }
        val head = page.captcha.take(4).map { it.toInt() and 0xFF }
        check(page.captcha.size > 100 && (head.take(2) == listOf(0xFF, 0xD8) ||
            head == listOf(0x89, 0x50, 0x4E, 0x47) ||
            head.take(3) == listOf(0x47, 0x49, 0x46) ||
            head.take(2) == listOf(0x42, 0x4D)))
        "native login page loaded; captcha=${page.captcha.size} bytes"
    }

    @Test fun campus() = checkRead("campus") {
        val repo = com.buct.course.toolbox.campusnet.CampusNetRepository(context)
        fun requireMine(value: com.buct.course.toolbox.campusnet.CampusNetStatus) {
            check(com.buct.course.toolbox.campusnet.CampusNetParser.belongsTo(
                value.username, user.studentId.orEmpty(), user.username.orEmpty()))
        }
        val before = repo.cached()?.also(::requireMine)
        val read = repo.refresh()
        val cached = repo.cached()?.also(::requireMine)
        val error = read.exceptionOrNull()
        if (error != null) {
            check(before == cached)
            val label = when {
                error is com.buct.course.toolbox.campusnet.CampusSelfService.LoginRequired -> "login"
                error is com.buct.course.toolbox.campusnet.CampusSelfService.Unverified -> "mismatch"
                error.message.orEmpty().startsWith("当前网络未") -> "offline"
                error.message.orEmpty().startsWith("请使用 BUCT") -> "noWifi"
                error.message.orEmpty().startsWith("网关未") -> "unknown"
                error.message.orEmpty().startsWith("在线同步") -> "disabled"
                else -> "unreachable"
            }
            report("campus protected=$label")
            if (label == "unreachable") throw error
            "protected"
        } else {
            val status = read.getOrThrow()
            requireMine(status)
            check((status.online || status.selfService) && cached == status)
            if (status.selfService) "service" else "verified"
        }
    }

    @Test fun finance() = checkRead("finance") {
        readFinance()
    }

    private suspend fun readFinance(): String {
        val id = user.studentId.ifBlank { user.username }
        val fresh = FinanceClient.refresh(context, id)
        check(fresh.student != null || fresh.income.isNotEmpty() || fresh.cost.isNotEmpty())
        return "readable, vpn=${fresh.viaWebVpn}"
    }

    /** 真机仅记录字段覆盖数，校验本地回读，无金额、账号或原始文本输出。 */
    @Test fun income() = checkRead("income") {
        val id = user.studentId.ifBlank { user.username }
        val fresh = FinanceClient.refresh(context, id)
        val items = fresh.income
        val cached = com.buct.course.toolbox.finance.FinanceCache.load(context, id)
        report("income rows=" + items.size + " summaries=" + items.count { it.summary.isNotBlank() } +
            " projects=" + items.count { it.project.isNotBlank() } + " notes=" + items.count { it.note.isNotBlank() } +
            " departments=" + items.count { it.department.isNotBlank() } +
            " distinct=" + items.count { it.title != it.item } + " vpn=" + fresh.viaWebVpn)
        check(items.isNotEmpty() && items.any { it.title != it.item && it.title != "发放记录" })
        check(cached?.income == items)
        "readable"
    }

    @Test fun jwSession() = checkRead("jwSession") {
        val token = user.sessionState.token
        val client = com.buct.course.toolbox.jwnotice.JwNoticeClient()
        com.buct.course.toolbox.withJwSession(context, user, client) { client.fetchFullSnapshot() }
        check(user.sessionState.isCurrent(token))
        academicBody { api.validateCookie(school, it) }
        "readable"
    }

    /** 只读校历和第二课堂，区分接口失败与预览的“没有上学期成绩”。 */
    @Test fun portal() = checkRead("portal") {
        val client = com.buct.course.toolbox.portal.PortalClient()
        client.importSidPortalCookies(BuctWebVpn.sidCookies())
        check(client.authenticateWithSso())
        report("portal authenticated")
        client.fetchCalendarSnapshot(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).format(java.util.Date()))
        "readable"
    }

    @Test fun scs() = checkRead("scs") {
        val client = com.buct.course.toolbox.scs.ScsClient()
        client.importSidPortalCookies(BuctWebVpn.sidCookies())
        check(client.authenticateWithSso())
        report("scs authenticated")
        client.fetchFullSnapshot()
        "readable"
    }

    @Test fun financeViaGateway() = checkRead("financeViaGateway") {
        val hosts = listOf("cwmh.buct.edu.cn", "cwcx.buct.edu.cn")
        checkNotNull(BuctWebVpn.ensureTicket())
        report("gateway session available")
        hosts.forEach(BuctWebVpn::markDirectFailed)
        try {
            val result = readFinance()
            report("finance $result")
            check(result == "readable, vpn=true")
            "complete"
        } finally {
            hosts.forEach(BuctWebVpn::clearPreferVpn)
        }
    }

    @Test fun toolbox() = checkRead("toolbox") {
        val results = listOf("jwnotice", "scs", "portal").map { module ->
            val result = ToolboxPreviewRefresher.refreshAll(context, user, listOf(module)).single().success
            report("$module readable=$result")
            result
        }
        check(results.all { it })
        "complete"
    }
}
