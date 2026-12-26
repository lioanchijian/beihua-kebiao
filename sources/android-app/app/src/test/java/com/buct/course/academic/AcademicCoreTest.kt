package com.buct.course.academic

import com.buct.course.model.SchoolConfig
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcademicCoreTest {
    @Test fun cookiesMatchDomainPathSecureExpiryAndStayAccountScoped() {
        val store = AcademicSessionStore()
        val a = store.session("school", "a", "https://jw.example.edu.cn/jsxsd")
        val b = store.session("school", "b", "https://jw.example.edu.cn/jsxsd")
        val url = "https://jw.example.edu.cn/jsxsd/index".toHttpUrl()
        a.cookies.saveFromResponse(url, listOf(Cookie.parse(url, "sid=A; Path=/jsxsd; Secure")!!,
            Cookie.parse(url, "root=ROOT; Path=/; Secure")!!))
        assertEquals(2, a.cookies.loadForRequest(url).size)
        assertTrue(b.cookies.loadForRequest(url).isEmpty())
        assertTrue(a.cookies.loadForRequest("http://jw.example.edu.cn/jsxsd/index".toHttpUrl()).isEmpty())
        assertEquals(1, a.cookies.loadForRequest("https://jw.example.edu.cn/other".toHttpUrl()).size)
        assertTrue(a.cookies.loadForRequest("https://other.example.edu.cn/jsxsd/index".toHttpUrl()).isEmpty())
        val epoch = a.epoch
        a.invalidate()
        assertNotEquals(epoch, a.epoch)
        assertTrue(a.cookies.loadForRequest(url).isEmpty())
    }

    @Test fun redirectCookiesAreKeptButUnapprovedHostsAreNeverRequested() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val school = testSchool(server, AcademicSystem.SOUTHSOFT)
            val session = AcademicSessionStore().session(school.id, "a", school.fullBasePath)
            val http = AcademicHttpTransport(school, session)
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/jsxsd/home")
                .addHeader("Set-Cookie", "sid=step1; Path=/jsxsd"))
            server.enqueue(MockResponse().setBody("ready"))
            assertEquals("ready", http.get(http.appUrl("start")).text)
            server.takeRequest()
            assertEquals("sid=step1", server.takeRequest().getHeader("Cookie"))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://untrusted.invalid/login"))
            try {
                http.get(http.appUrl("start"))
                fail("An unapproved redirect must stop before credentials leave the school")
            } catch (e: AcademicException) { assertEquals(AcademicStatus.UNTRUSTED_URL, e.status) }
            assertEquals(3, server.requestCount)
        } finally { server.shutdown() }
    }

    companion object {
        fun testSchool(server: MockWebServer, system: AcademicSystem): SchoolConfig =
            SchoolConfig("test", "Test", server.url("/").host + ":" + server.url("/").port, "http").apply {
                basePath = "/jsxsd"
                academicSystem = system.id
            }
    }
}
