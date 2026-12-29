package com.buct.course.toolbox.homework

import com.buct.course.toolbox.theol.TheolCourseInfo
import com.buct.course.toolbox.theol.TheolHomeworkItem
import com.buct.course.toolbox.theol.TheolParser
import com.buct.course.toolbox.theol.TheolResourcePage
import com.buct.course.toolbox.theol.TheolTestItem
import com.buct.course.schedule.ScheduleCourseRecord
import org.junit.Assert.*
import org.junit.Test

class TheolCourseIndexTest {
    private fun course(id: Int, name: String) =
        TheolCourseInfo(id.toString(), name, "homework", TheolParser.buildCourseHomeUrl(id.toString()))

    @Test fun semesterCanStartBeyondThePortalAndIncludeMultipleClassrooms() {
        val catalog = (1..73).map { course(it, if (it in 20..21) "大学物理（Ⅱ）" else "课程$it") }
        val index = TheolCourseIndex(catalog + catalog.first())
        val plan = index.ordered(listOf("大学物理 II", "大学物理2"), setOf("42"), catalog.take(19), false)
        assertEquals(listOf("20", "21", "42"), plan.take(3).map { it.lid })
        assertEquals(22, plan.size)
        assertEquals(73, index.ordered(listOf("大学物理Ⅱ"), emptySet(), catalog.take(19), true).size)
        assertEquals(73, index.ordered(emptyList(), emptySet(), catalog.take(19), false).size)
        assertTrue(index.matches("大学物理Ⅰ").isEmpty())
        assertTrue(index.matches("课程8").none { it.lid == "18" })
        assertTrue(index.matches(" ").isEmpty())
    }

    @Test fun portalAndOnclickCatalogUseSchoolEntryInsteadOfOneLayout() {
        val catalog = TheolParser.parseCatalogCourses("""
            <a href="/meol/lesson/init_course.jsp?lid=20">力学</a>
            <a onclick="open('/meol/homepage/course/course_index.jsp?courseId=21')">力学</a>
            <a href="/meol/jpk/course/layout/newpage/index.jsp?courseId=20">力学</a>
            <a onclick="open('/meol/homepage/course/course_index.jsp?courseId=0')">空</a>
        """.trimIndent())
        assertEquals(listOf("20", "21"), catalog.map { it.lid })
        assertEquals("https://course.buct.edu.cn/meol/homepage/course/course_index.jsp?courseId=20", catalog.first().url)
        val (hw, tests) = TheolParser.parsePendingCourses("""
            <a href="/meol/lesson/init_course.jsp?lid=20&amp;t=hw">力学</a>
            <a onclick="go('index.jsp?t=test&amp;courseId=21')">测验</a>
        """)
        assertEquals("20", hw.single().lid)
        assertEquals("21", tests.single().lid)
    }

    @Test fun teacherFollowsTheClassroomEvenWhenTheHeaderMovesOrThePortalRepeatsIt() {
        val rooms = TheolParser.parseCatalogCourses("""
            <table><tr><td><a href="/meol/lesson/init_course.jsp?lid=20">物理</a></td>
                       <td><a href="/meol/lesson/init_course.jsp?lid=21">物理</a></td>
                       <td>同一行的其他课</td></tr></table>
            <table><thead><tr><th>课程</th><th>班号</th><th>主讲 教师</th><th>操作</th></tr></thead>
              <tr><td><a onclick="go('course_index.jsp?courseId=21')">物理</a></td>
                  <td>二班</td><td><span>乙老师</span></td><td>查看</td></tr>
              <tr><td><a onclick="go('course_index.jsp?courseId=20')">物理</a></td>
                  <td>一班</td><td> 甲老师 </td><td>查看</td></tr>
            </table>
            <table><tr><th>任课教师</th><th>课程</th></tr>
              <tr><td>丙老师、丁老师</td><td><a href="/meol/lesson/init_course.jsp?lid=22">实验</a></td></tr>
            </table>
            <table><tr><th>课程</th><th>发布人</th></tr>
              <tr><td><a href="/meol/lesson/init_course.jsp?lid=23">实验</a></td><td>助教</td></tr>
            </table>
        """.trimIndent())
        assertEquals(mapOf("20" to "甲老师", "21" to "乙老师", "22" to "丙老师、丁老师", "23" to ""),
            rooms.associate { it.lid to it.teacher })
    }

    @Test fun eachInstructorKeepsTheirOwnAssignmentsTestsAndResourcesEvenForReusedIds() {
        val rooms = listOf(course(20, "物理").copy(teacher = "甲老师"), course(21, "物理").copy(teacher = "乙老师"))
        val card = TheolCourseCard(
            scheduleName = "物理", scheduleTeacher = "甲老师", classrooms = rooms,
            homeworks = rooms.flatMapIndexed { index, room ->
                (1..(4 + index * 2)).map { TheolHomeworkItem(it.toString(), room.lid, "物理", "练习", "", publisher = "助教") }
            },
            tests = rooms.map { TheolTestItem("1", it.lid, "物理", "测验", "", "") },
            resourcePages = rooms.map { TheolResourcePage(it.lid, "物理", "same", "", emptyList()) }
        )
        assertEquals(10, card.forClassroom(null)!!.homeworks.size)
        assertNull(card.forClassroom("unknown"))
        for ((index, room) in rooms.withIndex()) {
            val selected = requireNotNull(card.forClassroom(room.lid))
            assertEquals(room.teacher, card.labelFor(room.lid))
            assertEquals(4 + index * 2, selected.homeworks.size)
            assertTrue(selected.homeworks.all { it.lid == room.lid })
            assertEquals(room.lid, selected.tests.single().lid)
            assertEquals(room.lid, selected.resourcePages.single().lid)
        }
        val unlabeled = card.copy(classrooms = rooms.map { it.copy(teacher = "") })
        assertEquals("课堂 2", unlabeled.labelFor("21"))
        assertEquals("", unlabeled.labelFor("unknown"))
        val shared = card.copy(classrooms = rooms.map { it.copy(teacher = "甲老师") })
        assertNotEquals(shared.labelFor("20"), shared.labelFor("21"))
    }

    @Test fun followOnlyReadOnlyCampusColumnsAndQueryOnlyPaging() {
        val base = "https://course.buct.edu.cn/meol/common/hw/student/hwtask.jsp?pagingPage=1"
        val links = TheolParser.extractHomeworkColumnUrls("""
            <a href="?pagingPage=2">下一页</a>
            <a onclick="window.open('/meol/buildless/colUrlStuView.do?column=1')">平时作业</a>
            <a href="javascript:open('/meol/common/hw/student/hwtask_blended.jsp')">线上作业</a>
            <a href="hwtask.submit.jsp?hwtid=9">提交作业</a>
            <a href="https://invalid.example/meol/common/hw/student/hwtask.jsp">作业</a>
            <a href="https://course.buct.edu.cn:9443/meol/common/hw/student/hwtask.jsp">作业</a>
            <a href="https://user@course.buct.edu.cn/meol/common/hw/student/hwtask.jsp">作业</a>
            <a href="/meol/unknown/hwtask.jsp">作业</a>
        """, base)
        assertEquals(listOf(base.dropLast(1) + "2",
            "https://course.buct.edu.cn/meol/buildless/colUrlStuView.do?column=1",
            "https://course.buct.edu.cn/meol/common/hw/student/hwtask_blended.jsp"), links)
    }

    @Test fun bothFormatsKeepUnscoredAssignmentsAndDeduplicateTheSameTask() {
        val row = """<tr><td><a href="view.jsp?hwtid=11">平时作业</a></td>
            <td>不限</td><td>--</td><td>任课教师</td>
            <td><a class="enter" href="submit.jsp?hwtid=11">提交作业</a>
            <a class="view disabled" href="view.jsp?hwtid=11">查看结果</a></td></tr>"""
        val html = """<table class="valuelist">$row$row</table>
            <table class="valuelist">
            <tr><th>标题</th><td><a href="view.jsp?hwtid=12">实验</a></td></tr>
            <tr><th>评分</th><td>0</td></tr></table>"""
        val items = TheolParser.parseHomeworkPage(html, "https://course.buct.edu.cn/meol/common/hw/student/hwtask.jsp",
            "20", "力学", 0L)
        assertEquals(listOf("11", "12"), items.map { it.hwtid })
        assertFalse(items.first().isFinished())
        assertTrue(items.first().canSubmit)
        assertTrue(items.last().isFinished())
    }

    @Test fun onlyExplicitUnbuiltCoursePageCanBeTreatedAsUnbuilt() {
        val script = "<script>alert('只有注册用户才可以提交错误报告')</script>"
        val hint = "<p>课程尚未建设</p>"
        assertTrue(TheolParser.isUnbuiltCourse(script + "<div>课程 <span>尚未建设</span></div>"))
        assertFalse(TheolParser.isUnbuiltCourse(script))
        assertFalse(TheolParser.isUnbuiltCourse(hint))
        assertFalse(TheolParser.isUnbuiltCourse(script + "<script>alert('课程尚未建设')</script>"))
        assertFalse(TheolParser.isUnbuiltCourse(script + hint + "<input type='password'>"))
        assertFalse(TheolParser.isUnbuiltCourse(script + hint + "请重新登录"))
        assertFalse(TheolParser.isUnbuiltCourse(script + hint + "Permission Denied"))
        assertFalse(TheolParser.isUnbuiltCourse(script + hint + "<table class=valuelist></table>"))
    }

    @Test fun aClosedClassroomDoesNotHideTheOtherInstructorsWorkOrMisattributeFailures() {
        val card = TheolCourseCard("实验", classrooms = listOf(course(1,"实验"), course(2,"实验")),
            failures = mapOf("2" to setOf("资料")), unbuiltLids = setOf("1"))
        assertFalse(card.unbuilt)
        assertTrue(card.forClassroom("1")!!.unbuilt)
        assertTrue(card.forClassroom("1")!!.error.isEmpty())
        assertFalse(card.forClassroom("2")!!.unbuilt)
        assertEquals(setOf("资料"), card.forClassroom("2")!!.failedSections)
    }

    @Test fun cachedAndFreshCatalogsResolveTheSameTeachersWithoutDependingOnOrder() {
        val lessons = listOf(ScheduleCourseRecord("class", "物理", "甲老师", "", 1, 1, 2, "1-12"))
        val snapshot = HomeworkSnapshot(
            homeworks = listOf(TheolHomeworkItem("1", "21", "物理", "练习", "")),
            tests = listOf(TheolTestItem("3", "20", "物理", "期中", "", "")),
            courseNames = mapOf("20" to "物理", "21" to "物理", "22" to "上学期的课"),
            courseTeachers = mapOf("20" to "甲老师", "21" to "乙老师", "22" to "丙老师")
        )
        val cached = snapshot.courseCards(lessons + lessons).single()
        assertTrue(cached.cachedOnly)
        assertEquals(listOf("甲老师", "乙老师"), cached.classrooms.map { it.teacher })
        val legacy = snapshot.copy(courseNames = emptyMap()).courseCards(lessons).single()
        assertEquals("乙老师", legacy.labelFor("21"))
        val loaded = snapshot.courseCards(lessons, listOf(course(21, "物理").copy(teacher = "新老师"), course(20, "物理"))).single()
        assertFalse(loaded.cachedOnly)
        assertEquals("甲老师", loaded.labelFor("20"))
        assertEquals("新老师", loaded.labelFor("21"))
        assertEquals(cached.homeworks, loaded.forClassroom("21")!!.homeworks)
        assertEquals(cached.tests, loaded.forClassroom("20")!!.tests)
        assertTrue(snapshot.courseCards(emptyList()).isEmpty())
    }

    @Test fun partialPortalKeepsMissingTeacherUntilTheCompleteCatalogConfirmsRemoval() {
        val lessons = listOf(ScheduleCourseRecord("p", "物理", "甲老师", "", 1, 1, 2, "1-12"))
        val snapshot = HomeworkSnapshot(
            homeworks = listOf("20", "21").map { TheolHomeworkItem("1", it, "物理", "练习", "") },
            tests = listOf(TheolTestItem("3", "21", "物理", "期中", "", "")),
            courseNames = mapOf("20" to "物理", "21" to "物理"),
            courseTeachers = mapOf("20" to "甲老师", "21" to "乙老师")
        )
        val portal = listOf(course(20, "物理").copy(teacher = "新老师"))
        val mixed = snapshot.courseCards(lessons, portal, partialCatalog = true).single()
        assertEquals(setOf("21"), mixed.cachedLids)
        assertEquals("新老师", mixed.labelFor("20"))
        assertFalse(mixed.forClassroom("20")!!.cachedOnly)
        val second = mixed.forClassroom("21")!!
        assertTrue(second.cachedOnly)
        assertEquals("乙老师", second.labelFor("21"))
        assertEquals("21", second.homeworks.single().lid)
        assertEquals("21", second.tests.single().lid)
        val missingBoth = snapshot.courseCards(lessons, listOf(course(1, "其他")), partialCatalog = true).single()
        assertTrue(missingBoth.cachedOnly)
        assertEquals(2, missingBoth.homeworks.size)
        val complete = snapshot.courseCards(lessons, portal).single()
        assertNull(complete.forClassroom("21"))
        assertEquals("20", complete.homeworks.single().lid)
        assertTrue(complete.tests.isEmpty())
    }

    @Test fun oldPartialAndExpiredCachesRefreshWithoutLosingCurrentData() {
        val now = 2_000_000L
        val snapshot = HomeworkSnapshot(syncedAt = now, parserVersion = TheolParser.PARSER_VERSION)
        assertFalse(snapshot.needsRefresh(now))
        assertTrue(snapshot.copy(parserVersion = 0).needsRefresh(now))
        assertFalse(snapshot.copy(incompleteSources = true).needsRefresh(now + 60_000))
        assertTrue(snapshot.copy(failedCourseCount = 1).needsRefresh(now + 120_000))
        assertTrue(snapshot.copy(incompleteSources = true).needsRefresh(now + 120_000))
        assertTrue(snapshot.needsRefresh(now + 30 * 60_000))
        assertTrue(snapshot.needsRefresh(now - 10))
    }
}
