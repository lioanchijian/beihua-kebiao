package com.buct.course.network

import com.buct.course.manager.SessionStateStore
import com.buct.course.manager.UserManager
import com.buct.course.model.SchoolConfig
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CourseApiClientSessionBindingTest {
    @Test fun aRequestStartedForAnOldSessionCannotBorrowTheReplacement() = withServer { api, sessions, school, server ->
        val old = sessions.replace("session-binding-test")
        server.enqueue(MockResponse().setBody("current response"))
        val result = api.runWithSession(old) {
            sessions.replace(old.accountStorageKey)
            api.fetchPageHiddenParamsSync(school)
        }
        assertNull(result)
        assertEquals(0, server.requestCount)
        assertEquals("current response", api.runWithSession(sessions.token) { api.fetchPageHiddenParamsSync(school) })
        assertEquals(1, server.requestCount)
    }

    @Test fun aCallbackFollowUpKeepsItsOriginalSessionAfterCookieReplacement() = withServer { api, sessions, school, server ->
        val old = sessions.replace("session-binding-test")
        server.enqueue(MockResponse().setBody("first response"))
        server.enqueue(MockResponse().setBody("must not be fetched by the old callback"))
        val done = CountDownLatch(1)
        val followUp = AtomicReference<String?>()
        val error = AtomicReference<Throwable?>()
        val call = api.runWithSession(old) {
            api.validateCookie(school, object : Callback {
                override fun onFailure(call: Call, e: IOException) { error.set(e); done.countDown() }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.close()
                        sessions.replace(old.accountStorageKey)
                        followUp.set(api.fetchPageHiddenParamsSync(school))
                    } catch (failure: Throwable) { error.set(failure) }
                    finally { done.countDown() }
                }
            })
        }
        try {
            assertTrue("The first callback must complete", done.await(5, TimeUnit.SECONDS))
            assertNull(error.get())
            assertNull(followUp.get())
            assertEquals(1, server.requestCount)
        } finally { call.cancel() }
    }

    @Test fun refreshAlwaysRequestsSelectedTermAndNeverAcceptsLoginAsTimetable() = withServer { _, _, school, server ->
        runBlocking {
            for ((semester, code) in listOf(1 to 3, 2 to 12, 3 to 16)) {
                server.enqueue(MockResponse().setBody("""{"kbList":[]}"""))
                assertEquals("""{"kbList":[]}""", academicSchedule(school, "2025-2026-$semester"))
                val request = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("xnm=2025&xqm=$code", request.body.readUtf8())
                assertEquals("no-cache", request.getHeader("Cache-Control"))
            }
            server.enqueue(MockResponse().setBody("""{"code":901,"items":[]}"""))
            val expired = runCatching { academicSchedule(school, "2025-2026-3") }.exceptionOrNull()
            assertEquals(901, (expired as SessionExpiredException).statusCode)
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun pagedRoomsUseEachPeriodsBitMaskAndIncludeLastPageNorthRooms() = withServer { _, _, school, server ->
        runBlocking {
            for (period in listOf(1, 5, 10)) {
                server.enqueue(MockResponse().setBody("""{"totalCount":2,"items":[{"sfybyy":"1","cdmc":"二教D-100"}]}"""))
                server.enqueue(MockResponse().setBody("""{"totalCount":2,"items":[{"cdmc":"北201","jxlmc":"北区第二教学楼C"}]}"""))
                val rooms = EmptyClassroomApi.load(school, "2026-2027-1", 12, 3, period, 2)
                assertEquals("二教C", rooms.single().building)
                for (page in 1..2) {
                    val body = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8().split('&')
                    assertTrue("xqh_id=2" in body)
                    assertTrue("zcd=2048" in body)
                    assertTrue("xqj=3" in body)
                    assertTrue("jcd=" + (1 shl (period - 1)) in body)
                    assertTrue("queryModel.currentPage=$page" in body)
                }
            }
        }
    }

    @Test fun duplicateOrMissingPagesCannotLookLikeAnEmptyBuilding() = runBlocking {
        val page = """{"totalCount":2,"items":[{"cdmc":"一教A-102"}]}"""
        for (bad in listOf(page, """{"items":[]}""", """{"success":false,"items":[]}""")) {
            assertTrue(runCatching { academicRows { if (it == 1) page else bad } }.exceptionOrNull() is IOException)
        }
    }

    @Test fun snapshotKeepsNorthRoomAliasesTogetherAndSkipsOnlyTheRemoteSlot() {
        val item = SchoolTimetableItem("X", "示例", "班", "教师",
            "星期三第1-2节{1-16周}；星期三第5-6节{1-16周}", "网络教学；北区第二教学楼 D－201", "", "")
        val data = SchoolTimetableParser.parse(listOf(item, item.copy(
            timeText = "星期三第10-11节{1-16周}", locationText = "二教D-201"
        )), "2026-2027-1")
        val room = data.buildings.single().rooms.single()
        assertEquals("二教D", room.building)
        assertEquals(LocalRoomState.FREE, room.statusAt(12, 3, 1).state)
        assertEquals(LocalRoomState.CLASS, room.statusAt(12, 3, 5).state)
        assertEquals(LocalRoomState.CLASS, room.statusAt(12, 3, 10).state)
        assertEquals("二教", SchoolTimetableParser.northBuilding("教二-204", "一教A"))
        assertEquals("二教C", SchoolTimetableParser.northBuilding("教二-204", "第二教学楼C"))
    }

    private fun withServer(block: (CourseApiClient, SessionStateStore, SchoolConfig, MockWebServer) -> Unit) {
        val server = MockWebServer()
        val sessions = UserManager.getInstance().sessionState
        val originalAccount = sessions.token.accountStorageKey
        server.start()
        try {
            val url = server.url("/")
            val school = SchoolConfig("session-test", "Session test", "${url.host}:${url.port}", "http")
            block(CourseApiClient.getInstance(), sessions, school, server)
        } finally {
            sessions.replace(originalAccount)
            server.shutdown()
        }
    }
}
