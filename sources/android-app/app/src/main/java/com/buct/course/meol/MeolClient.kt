package com.buct.course.meol

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 北化在线的一门课程空间（对应 MEOL 的一个 lid）。 */
data class MeolCourse(
    val lid: String,
    /** 课程名（已按 GBK 正确解码） */
    val name: String,
    /** 「单元学习」栏目的 columnId */
    val unitColumnId: String = "",
    /** 「课程资源」栏目的 columnId */
    val resourceColumnId: String = ""
)

/** 待交作业。 */
data class MeolHomework(
    val hwtid: String,
    val title: String,
    /** 所属课程名，可能为空（全局列表不带课程名） */
    val courseName: String,
    val deadline: String,
    val status: String = ""
)

/** 在线测试。 */
data class MeolTest(
    val testId: String,
    val title: String,
    val startTime: String,
    val endTime: String,
    val attempts: String = ""
)

/** 「单元学习」里的一个单元。 */
data class MeolUnit(
    val title: String,
    /** 单元跳转地址（colUrlStuView.do?columnId=...） */
    val url: String
)

/** 单元下的一个资源（课件/音视频等）。 */
data class MeolResource(
    val title: String,
    /** 在线预览地址 */
    val previewUrl: String,
    /** 下载地址，可能为空 */
    val downloadUrl: String
)

class MeolAuthException(message: String) : IOException(message)

/**
 * 北化在线（THEOL / MEOL）客户端。
 *
 * 注意：MEOL 页面是 **GBK** 编码，必须按响应头 charset 解码，否则课程名全是乱码。
 *
 * 课程列表说明：`course_list.jsp` 返回的是「未结课」课程，不等于当前学期在修。
 * 上层应以教务课表为准，这里只负责把 MEOL 的课程空间挂上去。
 */
object MeolClient {

    private const val BASE = "https://course.buct.edu.cn"
    private const val SID = "https://sidportal.buct.edu.cn"
    private const val SSO_SERVICE = "$BASE/meol/homepage/common/sso_login.jsp"
    private const val COURSE_LIST = "$BASE/meol/welcomepage/student/course_list.jsp"
    private const val HOMEWORK_LIST = "$BASE/meol/common/hw/student/hwtask.jsp?tagbug=client&strStyle=new03"
    private const val TEST_LIST = "$BASE/meol/common/question/test/student/list.jsp"

    private val CHARSET_REGEX = Regex("""charset=([\w-]+)""", RegexOption.IGNORE_CASE)
    private val COURSE_LINK_REGEX = Regex(
        """init_course\.jsp\?lid=(\d+)[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val COLUMN_REGEX = Regex(
        """columnId=(\d+)[^>]*>\s*(单元学习|课程资源|在线测试|答疑讨论)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val IFRAME_REGEX = Regex("""<iframe[^>]+src="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val HW_ROW_REGEX = Regex(
        """hwtask\.view\.jsp\?hwtid=(\d+)[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TEST_ROW_REGEX = Regex(
        """stu_qtest_pre\.jsp\?testId=([^"'&]+)[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val cookieJar = object : CookieJar {
        private val store = mutableListOf<Cookie>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(store) {
            cookies.forEach { incoming ->
                store.removeAll {
                    it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path
                }
                if (incoming.expiresAt > System.currentTimeMillis()) store += incoming
            }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(store) {
            store.removeAll { it.expiresAt <= System.currentTimeMillis() }
            store.filter { it.matches(url) }.toList()
        }
        fun clear() = synchronized(store) { store.clear() }
        fun header(): String = synchronized(store) {
            store.joinToString("; ") { "${it.name}=${it.value}" }
        }
    }

    fun cookieHeader(): String = cookieJar.header()

    fun courseWebUrl(lid: String): String =
        "$BASE/meol/jpk/course/layout/newpage/index.jsp?courseId=$lid"

    fun homeworkWebUrl(): String = HOMEWORK_LIST

    fun testWebUrl(): String = TEST_LIST

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    private val sessionLock = Any()

    @Volatile private var loggedIn = false

    fun hasSession(): Boolean = loggedIn

    /** 退出登录时由 [com.buct.course.portal.PortalSsoManager.clearAll] 调用。 */
    fun clearSession() {
        cookieJar.clear()
        loggedIn = false
    }

    /** 用统一认证 TGC 登录 MEOL。 */
    fun login(tgc: String, sidCookies: String = "") {
        if (tgc.isBlank()) throw MeolAuthException("缺少统一认证会话，请先登录")
        synchronized(sessionLock) {
            cookieJar.clear()
            loggedIn = false
            val casUrl = "$SID/login?service=${URLEncoder.encode(SSO_SERVICE, "UTF-8")}"
            val cookieHeader = buildString {
                append("SOURCEID_TGC=").append(tgc)
                if (sidCookies.isNotBlank()) append("; ").append(sidCookies)
            }
            val ok = runCatching {
                client.newCall(
                    Request.Builder().url(casUrl).header("Cookie", cookieHeader).get().build()
                ).execute().use { resp ->
                    decode(resp)
                    val finalUrl = resp.request.url.toString()
                    resp.isSuccessful && !finalUrl.contains("login", ignoreCase = true)
                }
            }.getOrElse { throw MeolAuthException("北化在线登录失败：${it.message}") }
            if (!ok) throw MeolAuthException("北化在线登录未通过")
            loggedIn = true
        }
    }

    /**
     * 拉取 MEOL 的课程空间（「未结课」课程，数量可能多于当前学期）。
     *
     * 上层应以教务课表为准，用 [MeolCourseMatcher] 做名称匹配。
     */
    fun fetchCourses(): List<MeolCourse> {
        requireSession()
        val html = getHtml(COURSE_LIST, "$BASE/meol/personal.do")
        val out = LinkedHashMap<String, MeolCourse>()
        for (m in COURSE_LINK_REGEX.findAll(html)) {
            val lid = m.groupValues[1]
            val name = cleanText(m.groupValues[2])
            if (lid.isBlank() || name.isBlank()) continue
            out[lid] = MeolCourse(lid = lid, name = name)
        }
        return out.values.toList()
    }

    /** 解析某门课的栏目 columnId（单元学习 / 课程资源）。 */
    fun fetchCourseColumns(course: MeolCourse): MeolCourse {
        requireSession()
        val url = "$BASE/meol/jpk/course/layout/newpage/index.jsp?courseId=${URLEncoder.encode(course.lid, "UTF-8")}"
        val html = getHtml(url, COURSE_LIST)
        var unit = course.unitColumnId
        var res = course.resourceColumnId
        for (m in COLUMN_REGEX.findAll(html)) {
            when (m.groupValues[2]) {
                "单元学习" -> unit = m.groupValues[1]
                "课程资源" -> res = m.groupValues[1]
            }
        }
        return course.copy(unitColumnId = unit, resourceColumnId = res)
    }

    /** 待交作业（全局列表）。 */
    fun fetchHomeworks(): List<MeolHomework> {
        requireSession()
        val html = getHtml(HOMEWORK_LIST, "$BASE/meol/personal.do")
        val out = ArrayList<MeolHomework>()
        for (m in HW_ROW_REGEX.findAll(html)) {
            val title = cleanText(m.groupValues[2])
            if (title.isBlank()) continue
            out += MeolHomework(
                hwtid = m.groupValues[1],
                title = title,
                courseName = "",
                deadline = "",
                status = ""
            )
        }
        return out
    }

    /** 某门课的在线测试列表。 */
    fun fetchTests(course: MeolCourse): List<MeolTest> {
        requireSession()
        val url = "$TEST_LIST?tagbug=client&cateId=${URLEncoder.encode(course.lid, "UTF-8")}&status=1&strStyle=flat"
        val html = getHtml(url, courseUrl(course.lid))
        val out = ArrayList<MeolTest>()
        for (m in TEST_ROW_REGEX.findAll(html)) {
            val testId = URLDecoder.decode(m.groupValues[1], "UTF-8")
            val title = cleanText(m.groupValues[2])
            if (title.isBlank()) continue
            out += MeolTest(testId = testId, title = title, startTime = "", endTime = "")
        }
        return out
    }

    /** 「单元学习」的单元列表。 */
    fun fetchUnits(course: MeolCourse): List<MeolUnit> {
        requireSession()
        val columnId = course.unitColumnId.ifBlank {
            return emptyList()
        }
        val url = "$BASE/meol/buildless/colUrlStuView.do?columnId=$columnId"
        val html = getHtml(url, courseUrl(course.lid))
        // 单元页是 iframe 壳，真正的单元在 resFolderViewList.do 里
        val iframe = IFRAME_REGEX.find(html)?.groupValues?.get(1).orEmpty()
        if (iframe.isNotBlank()) {
            val inner = getHtml(absolutize(iframe), url)
            return parseUnits(inner, url)
        }
        return parseUnits(html, url)
    }

    /** 单元下的资源列表。 */
    fun fetchUnitResources(course: MeolCourse, unit: MeolUnit): List<MeolResource> {
        requireSession()
        val html = getHtml(unit.url, courseUrl(course.lid))
        return parseResources(html)
    }

    // ---------------- 内部 ----------------

    private fun parseUnits(html: String, referer: String): List<MeolUnit> {
        val out = ArrayList<MeolUnit>()
        val linkRegex = Regex(
            """<a[^>]+href="([^"]*(?:resFolderViewList|onlinepreview|course_column)[^"]*)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (m in linkRegex.findAll(html)) {
            val title = cleanText(m.groupValues[2])
            if (title.isBlank()) continue
            out += MeolUnit(title = title, url = absolutize(m.groupValues[1]))
        }
        return out.distinctBy { it.url }
    }

    private fun parseResources(html: String): List<MeolResource> {
        val out = ArrayList<MeolResource>()
        val linkRegex = Regex(
            """<a[^>]+href="([^"]*(?:onlinepreview|download_preview)[^"]*)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (m in linkRegex.findAll(html)) {
            val title = cleanText(m.groupValues[2])
            if (title.isBlank()) continue
            val url = absolutize(m.groupValues[1])
            val isDownload = url.contains("download_preview")
            out += MeolResource(
                title = title,
                previewUrl = if (isDownload) "" else url,
                downloadUrl = if (isDownload) url else ""
            )
        }
        return out.distinctBy { it.title to it.previewUrl to it.downloadUrl }
    }

    private fun courseUrl(lid: String) =
        "$BASE/meol/jpk/course/layout/newpage/index.jsp?courseId=${URLEncoder.encode(lid, "UTF-8")}"

    private fun getHtml(url: String, referer: String): String {
        requireSession()
        val req = Request.Builder()
            .url(url)
            .header("Referer", referer)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("北化在线请求失败（HTTP ${resp.code}）")
            decode(resp)
        }
    }

    /** MEOL 页面是 GBK，必须按 charset 解码。 */
    private fun decode(resp: Response): String {
        val bytes = resp.body?.bytes() ?: return ""
        val ct = resp.header("Content-Type").orEmpty()
        val charsetName = CHARSET_REGEX.find(ct)?.groupValues?.get(1)
            ?: if (ct.contains("text/html", true)) "GBK" else "UTF-8"
        return runCatching { String(bytes, charset(charsetName)) }
            .getOrElse { String(bytes, Charsets.UTF_8) }
    }

    private fun cleanText(raw: String): String =
        raw.replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()

    private fun absolutize(raw: String): String {
        val s = raw.trim()
        return when {
            s.startsWith("http") -> s
            s.startsWith("//") -> "https:$s"
            s.startsWith("/") -> "$BASE$s"
            else -> "$BASE/meol/$s"
        }
    }

    private fun requireSession() {
        if (!loggedIn) throw MeolAuthException("北化在线会话未建立，请先登录")
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"
}
