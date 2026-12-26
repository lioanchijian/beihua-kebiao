package com.buct.course.academic

import com.buct.course.model.SchoolConfig
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AcademicRegressionTest {
    @Test fun expandingOneSectionKeepsOtherClassesAndRounds() {
        fun course(section: String, round: String) = com.buct.course.model.Course().apply {
            courseId = "C1"
            classId = section
            completeParams = mutableMapOf("academic_scope_id" to round)
        }
        val first = course("S1", "round1")
        val second = course("S2", "round1")
        val otherRound = course("S1", "round2")
        val refreshed = course("S1", "round1").apply { teacher = "Updated" }
        val merged = AcademicCourseBridge.mergeSections(listOf(first, second, otherRound), first, listOf(refreshed))
        assertEquals(3, merged.size)
        assertSame(refreshed, merged.first())
        val bySection = merged.associateBy { it.completeParams["academic_scope_id"] to it.classId }
        assertSame(second, bySection["round1" to "S2"])
        assertSame(otherRound, bySection["round2" to "S1"])
        assertEquals("Updated", bySection["round1" to "S1"]?.teacher)
    }

    @Test fun academicUrlsKeepTheApplicationRoot() {
        assertEquals("", AcademicAddress.parse("https://jw.example.edu.cn/framework/xsMainV.htmlx")!!.basePath)
        assertEquals("", AcademicAddress.parse("http://jw.example.edu.cn/default2.aspx")!!.basePath)
        assertEquals("/custom_jsxsd", AcademicAddress.parse("https://jw.example.edu.cn/custom_jsxsd/")!!.basePath)
        assertEquals("/jwglxt", AcademicAddress.parse("https://jw.example.edu.cn/jwglxt/xtgl/login_slogin.html")!!.basePath)
        assertFalse(AcademicUrlPolicy.isAllowed("https://jw.example.edu.cn:8443/", "https", listOf("jw.example.edu.cn")))
        assertFalse(AcademicUrlPolicy.isAllowed("http://jw.example.edu.cn/", "https", listOf("jw.example.edu.cn")))
        assertFalse(AcademicUrlPolicy.isAllowed("https://user@jw.example.edu.cn/", "https", listOf("jw.example.edu.cn")))
        val graduate = SchoolConfig("buct_yjs", "研究生", "gmis.buct.edu.cn", "https").apply {
            academicSystem = AcademicSystem.SOUTHSOFT.id
            basePath = ""
        }
        assertEquals("https://gmis.buct.edu.cn/home/stulogin", AcademicGatewayFactory.loginUrl(graduate))
    }

    @Test fun aWriteRedirectIsNeverReplayed() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val school = AcademicCoreTest.testSchool(server, AcademicSystem.SOUTHSOFT)
            val session = AcademicSessionStore().session(school.id, "a", school.fullBasePath)
            val http = AcademicHttpTransport(school, session)
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/replay"))
            try { http.writeGet(http.appUrl("operation")); fail("Write redirect must be unknown") }
            catch (e: AcademicException) { assertEquals(AcademicStatus.RESULT_UNKNOWN, e.status) }
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun oldPageCharsetAlsoAppliesToTheForm() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val school = AcademicCoreTest.testSchool(server, AcademicSystem.SOUTHSOFT)
            val session = AcademicSessionStore().session(school.id, "a", school.fullBasePath)
            val http = AcademicHttpTransport(school, session)
            val charset = java.nio.charset.Charset.forName("GBK")
            server.enqueue(MockResponse().addHeader("Content-Type","text/html; charset=GBK")
                .setBody(okio.Buffer().write("学生".toByteArray(charset))))
            server.enqueue(MockResponse().setBody("ok"))
            assertEquals("学生", http.get(http.appUrl("form")).text)
            http.postForm(http.appUrl("form"), listOf("role" to "学生"))
            server.takeRequest()
            assertEquals("role=%D1%A7%C9%FA", server.takeRequest().body.readUtf8())
        } finally { server.shutdown() }
    }
}
