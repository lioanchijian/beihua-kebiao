package com.buct.course.login

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchingMemoryCookieJarTest {
    @Test
    fun doesNotSendSecureCookieOverHttp() {
        val jar = MatchingMemoryCookieJar()
        val https = "https://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl()
        jar.saveFromResponse(
            https,
            listOf(
                Cookie.Builder()
                    .name("JSESSIONID")
                    .value("test-session")
                    .hostOnlyDomain("newjwc.tyust.edu.cn")
                    .path("/jwglxt")
                    .secure()
                    .build()
            )
        )

        assertTrue(
            jar.loadForRequest("http://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl()).isEmpty()
        )
    }

    @Test
    fun serializesOnlyCookiesMatchingTheTeachingHost() {
        val jar = MatchingMemoryCookieJar()
        jar.saveFromResponse(
            "https://sso1.tyust.edu.cn/login".toHttpUrl(),
            listOf(
                Cookie.Builder().name("SESSION").value("sso")
                    .hostOnlyDomain("sso1.tyust.edu.cn").path("/").secure().build()
            )
        )
        jar.saveFromResponse(
            "https://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl(),
            listOf(
                Cookie.Builder().name("JSESSIONID").value("jw")
                    .hostOnlyDomain("newjwc.tyust.edu.cn").path("/jwglxt").secure().build()
            )
        )

        assertEquals(
            "JSESSIONID=jw",
            jar.cookieHeaderFor("https://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl())
        )
    }

    @Test
    fun replacesSameNameDomainAndPathAndRemovesExpiredCookie() {
        val jar = MatchingMemoryCookieJar()
        val url = "https://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl()

        jar.saveFromResponse(url, listOf(sessionCookie("old")))
        jar.saveFromResponse(url, listOf(sessionCookie("new")))
        assertEquals("JSESSIONID=new", jar.cookieHeaderFor(url))

        jar.saveFromResponse(
            url,
            listOf(sessionCookie("deleted", expiresAt = System.currentTimeMillis() - 1L))
        )
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    @Test
    fun canSerializeOnlyCookiesSetByTeachingHost() {
        val jar = MatchingMemoryCookieJar()
        val teachingUrl = "https://newjwc.tyust.edu.cn/jwglxt/".toHttpUrl()
        jar.saveFromResponse(
            "https://sso1.tyust.edu.cn/login".toHttpUrl(),
            listOf(
                Cookie.Builder().name("SESSION").value("parent-domain-sso")
                    .domain("tyust.edu.cn").path("/").secure().build()
            )
        )
        jar.saveFromResponse(teachingUrl, listOf(sessionCookie("teaching-session")))

        assertTrue(jar.cookieHeaderFor(teachingUrl).contains("SESSION=parent-domain-sso"))
        assertEquals(
            "JSESSIONID=teaching-session",
            jar.cookieHeaderFor(teachingUrl, setByHost = "newjwc.tyust.edu.cn")
        )
    }

    @Test fun sidSessionSurvivesPortalRedirectAndOnlyReachesItsHttpsHost() {
        val jar = MatchingMemoryCookieJar()
        val sid = "https://sidportal.buct.edu.cn/login".toHttpUrl()
        val portal = "https://portal.buct.edu.cn/cas/login".toHttpUrl()
        jar.saveFromResponse(portal, listOf(Cookie.parse(portal, "_zte_cid_=sample; Domain=.buct.edu.cn; Path=/; Secure")!!))
        jar.seed("SOURCEID_TGC=old; SESSION=abc", sid.host)
        jar.seed("SOURCEID_TGC=fresh==", sid.host)
        assertEquals("fresh==", jar.loadForRequest(sid).single { it.name == "SOURCEID_TGC" }.value)
        assertEquals(setOf("_zte_cid_", "SESSION", "SOURCEID_TGC"), jar.loadForRequest(sid).map { it.name }.toSet())
        assertEquals(listOf("_zte_cid_"), jar.loadForRequest(portal).map { it.name })
        assertEquals(emptyList<Cookie>(), jar.loadForRequest("http://sidportal.buct.edu.cn/login".toHttpUrl()))
        assertEquals(listOf("_zte_cid_"), jar.loadForRequest("https://cwcx.buct.edu.cn/".toHttpUrl()).map { it.name })
    }

    private fun sessionCookie(value: String, expiresAt: Long? = null): Cookie {
        val builder = Cookie.Builder()
            .name("JSESSIONID")
            .value(value)
            .hostOnlyDomain("newjwc.tyust.edu.cn")
            .path("/jwglxt")
            .secure()
        expiresAt?.let(builder::expiresAt)
        return builder.build()
    }
}
