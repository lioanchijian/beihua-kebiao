package com.buct.course.network

import com.buct.course.academic.catalogGroupKey
import com.buct.course.academic.catalogSelectionKey
import com.buct.course.model.Course
import com.buct.course.utils.CourseParser
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BuctCourseCatalogTest {
    private val index = mapOf(
        "firstKklxdm" to "01", "firstXkkzId" to "round-a", "firstXkkzXh" to "first",
        "njdm_id" to "2024", "zyh_id" to "major", "jg_id" to "", "jg_id_1" to "dept",
        "xkxnm" to "2026", "xkxqm" to "12"
    )
    private val display = mapOf(
        "bklx_id" to "0", "xkkz_xh" to "", "bhbcyxkjxb" to "1", "cxcykclxxskg" to "0",
        "zxgbxkkg" to "1", "adzxk" to "0", "kxqxsbj" to "1", "glxxzgk" to "0", "sfkhk" to "1",
        "isinxksj" to "0", "xkkssj" to "2027-01-04 12:30:00", "xkjssj" to "2027-01-08 16:00:00"
    )

    @Test fun eachTabOwnsItsRoundAndVerificationField() {
        val tabs = BuctCourseCatalog.tabs("""
            <a onclick="queryCourse(this,'01','round-a','2024','major','first')">主修</a>
            <a onclick="return queryCourse ( this, '02', 'round-b', '2023', 'other', 'B+&amp;=' );">素质</a>
            <a onclick='queryCourse(this, "03", "round-c", "2024", "major", "third")'>网络</a>
            <a onclick="queryCourse(this,'01','round-a','2024','major','first')">重复入口</a>
        """, index)
        assertEquals(listOf("01", "02", "03"), tabs.map { it.kklxdm })
        val merged = BuctCourseCatalog.parameters(index, display, tabs[1])
        val form = BuctCourseCatalog.listForm(merged, 11, 20)
        assertEquals("B+&=", form["xkkz_xh"])
        assertEquals("round-b", form["xkkz_id"])
        assertEquals("2023", form["njdm_id"])
        assertEquals("other", form["zyh_id"])
        assertEquals("dept", form["jg_id"])
        assertEquals("11", form["kspage"])
        assertEquals("20", form["jspage"])
        assertTrue(BuctCourseCatalog.encode(form).contains("xkkz_xh=B%2B%26%3D"))
        assertFalse(form.containsKey("firstXkkzXh"))
    }

    @Test fun fourArgumentTabsAndFirstTabFallbackDoNotLeakVerificationFields() {
        val tabs = BuctCourseCatalog.tabs("""
            <a onclick="queryCourse(this,'01','round-a','2024','major')"></a>
            <a onclick="queryCourse(this,'02','round-b','2024','major')"></a>
        """, index)
        assertEquals("first", tabs[0].xkkzXh)
        assertEquals("", tabs[1].xkkzXh)
        assertEquals(listOf("分类 1", "分类 2"), tabs.map { it.title })
        assertEquals(tabs[0].copy(title = ""), BuctCourseCatalog.tabs("", index).single())
        assertTrue(BuctCourseCatalog.tabs("", emptyMap()).isEmpty())
    }

    @Test fun detailUsesTheListRowAndTheCurrentDisplayAndDoesNotSendUnrelatedFields() {
        val tab = CourseTabParam("02", "round-b", "2024", "major", "opaque+")
        val params = BuctCourseCatalog.parameters(index, display, tab)
        val course = CourseParser.parseCourseListFromJson("""
            {"tmpList":[{"kch_id":"a+b","kcmc":"示例课","jxb_id":"class","kklxdm":"02",
                         "cxbj":"1","fxbj":"1","dzm":"x&y"}]}
        """, params, display).single()
        val form = BuctCourseCatalog.detailForm(course, params)
        for (field in listOf("bhbcyxkjxb", "cxcykclxxskg", "zxgbxkkg", "adzxk", "kxqxsbj", "glxxzgk", "sfkhk")) {
            assertEquals(display.getValue(field), form[field])
        }
        assertTrue(tab.matches(course))
        assertEquals("1", form["cxbj"])
        assertEquals("1", form["fxbj"])
        assertEquals("opaque+", form["xkkz_xh"])
        assertEquals("round-b", form["xkkz_id"])
        assertEquals("2026", form["xkxnm"])
        assertEquals("dept", form["jg_id"])
        assertTrue(BuctCourseCatalog.encode(form).contains("dzm=x%26y"))
        assertTrue(BuctCourseCatalog.encode(form).contains("kch_id=a%2Bb"))
        assertFalse(form.containsKey("xkkssj"))
        assertEquals("当前不在选课时间内", course.viewOnlyReason())
        assertEquals("2027-01-04 12:30 至 2027-01-08 16:00", course.selectionWindow())
    }

    private fun section(id: String) = Course().apply {
        courseId = "one"
        classId = id
        jxbmc = "示例课-$id"
        name = "示例课"
        kklxdm = "01"
        _xkkz_id = "round-a"
    }

    private val namedTabs = BuctCourseCatalog.tabs("""
        <a onclick="queryCourse(this,'05','round-a','2024','major')"><span>主修课程</span></a>
        <a onclick="queryCourse(this,'12','round-b','2024','major')">素质 教育课<span class="badge">20</span></a>
        <a onclick="queryCourse(this,'07','round-c','2024','major')">网络课程（25门）</a>
        <a onclick="queryCourse(this,'07','round-c','2024','major')">重复入口</a>
    """, index)

    @Test fun tabNamesFollowTheSchoolEvenWhenCodesOrderOrNumberChange() {
        assertEquals(listOf("主修课程", "素质教育课", "网络课程"), namedTabs.map { it.title })
        val changed = BuctCourseCatalog.tabs("""
            <a onclick="queryCourse(this,'05','round-new','2024','major')">网络课程</a>
            <a onclick="queryCourse(this,'11','round-b','2024','major')" title="实践环节"></a>
        """, index)
        assertEquals(listOf("网络课程", "实践环节"), changed.map { it.title })
    }

    @Test fun sameNameAndClassIdStayWithinTheSelectedCategoryEvenAfterSearchingOrOpeningDetails() {
        val rows = namedTabs.map { tab -> section("same").apply {
            name = "实验（上）"
            kklxdm = tab.kklxdm
            _xkkz_id = tab.xkkzId
            catalogTabName = tab.title
        } }
        val online = BuctCourseCatalog.details(listOf(rows.last()), """[{"jxb_id":"same","jsxm":"乙老师"}]""").single()
        assertEquals("网络课程", online.catalogTabName)
        assertEquals(rows.last().catalogSelectionKey(), online.catalogSelectionKey())
        assertEquals(3, rows.distinctBy { it.catalogSelectionKey() }.size)
        assertEquals(3, rows.distinctBy { it.catalogGroupKey() }.size)
        val updated = rows.dropLast(1) + online
        for (query in listOf("", "实验(上)", "ONE", "乙老师")) {
            assertSame(online, BuctCourseCatalog.visibleCourses(updated, "网络课程", query).single())
        }
        assertTrue(BuctCourseCatalog.visibleCourses(updated, "主修课程", "乙老师").isEmpty())
        assertTrue(BuctCourseCatalog.visibleCourses(updated.dropLast(1), "网络课程", "").isEmpty())
        assertEquals(3, BuctCourseCatalog.visibleCourses(rows, null, "").size)
    }

    @Test fun firstPagesAreInterleavedAndLaterPagesCannotOverwriteOpenedRows() = runBlocking {
        val requests = mutableListOf<String>()
        var displayed = emptyList<Course>()
        val failed = readCoursePages(namedTabs, { page ->
            displayed = displayed + page
            if (displayed.size == 1) {
                displayed = BuctCourseCatalog.details(displayed, """[{"jxb_id":"same","jxdd":"A410"}]""")
            }
        }) { tab, start, end ->
            assertEquals(start + 9, end)
            requests += "${tab.title}-$start"
            when {
                start == 1 -> listOf(section("same").apply { catalogTabName = tab.title })
                tab == namedTabs[0] -> listOf(section("same")) // 教务重复返回最后一页
                tab == namedTabs[1] -> throw IOException()
                start == 11 -> listOf(section("extra").apply { catalogTabName = tab.title })
                else -> emptyList()
            }
        }
        assertEquals(listOf("主修课程-1", "素质教育课-1", "网络课程-1"), requests.take(3))
        assertEquals(7, requests.size)
        assertEquals(4, displayed.size)
        assertEquals("A410", displayed.first().location)
        assertEquals(setOf("素质教育课"), failed)
    }

    @Test fun expiredSessionOrCancellationStopsAllRemainingCategories() = runBlocking {
        for (cause in listOf(SessionExpiredException(901), CancellationException())) {
            var requests = 0
            val result = runCatching {
                readCoursePages(namedTabs, { fail() }) { _, _, _ -> requests++; throw cause }
            }
            assertSame(cause, result.exceptionOrNull())
            assertEquals(1, requests)
        }
    }

    @Test fun badPagesAreNotSuccessfulEndOfPagination() {
        for (bad in listOf("""{"msg":"暂不可用"}""", "{}", "[", "[{}]")) {
            assertTrue(runCatching { CourseParser.parseCoursePage(bad, index, display) }.isFailure)
        }
        for (blank in listOf("[]", """{"tmpList":[]}""", """{"courses":[]}""")) {
            assertTrue(CourseParser.parseCoursePage(blank, index, display).isEmpty())
        }
    }

    @Test fun reversedClassesPreserveTheirOwnTeachersLabelsAndRooms() {
        val rows = listOf(section("a"), section("b"))
        val result = BuctCourseCatalog.details(rows, """
            [{"jxb_id":"b","jsxm":"乙老师","sksj":"星期一","jxdd":"B教室"},
             {"jxb_id":"a","jsxx":"001/甲老师/职称","sksj":"星期六<br>星期六<br />星期六",
              "jxdd":"A410<br/>A407<BR>A408","yxzrs":"0","jxbrl":"274","kkxymc":"机电工程学院","jxms":"--"}]
        """)
        assertEquals("示例课-a", result[0].jxbmc)
        assertEquals("甲老师", result[0].teacher)
        assertEquals("星期六\n星期六\n星期六", result[0].time)
        assertEquals("A410\nA407\nA408", result[0].location)
        assertEquals(274, result[0].capacity)
        assertEquals(0, result[0].selected)
        assertEquals("机电工程学院", result[0].completeParams["kkxymc"])
        assertFalse(result[0].completeParams.containsKey("jxms"))
        assertEquals("乙老师", result[1].teacher)
        assertEquals("B教室", result[1].location)
        assertEquals(rows[0].getUuid(), result[0].getUuid())
        assertFalse(rows[0].completeParams.containsKey("kkxymc"))
        assertEquals(rows[0].catalogGroupKey(), rows[1].catalogGroupKey())
        assertNotEquals(rows[0].catalogGroupKey(), section("a").apply { _xkkz_id = "round-b" }.catalogGroupKey())
    }

    @Test fun rejectedIncompleteAndWrongClassResponsesDoNotBindToTheFirstRow() {
        val target = section("a")
        for (value in listOf("0", "\"0\"", "[]", "<html>error</html>", """[{"jxb_id":"other"}]""")) {
            val error = runCatching { BuctCourseCatalog.details(listOf(target), value) }.exceptionOrNull()
            assertTrue(error is BuctCourseCatalog.DetailError)
        }
    }
}
