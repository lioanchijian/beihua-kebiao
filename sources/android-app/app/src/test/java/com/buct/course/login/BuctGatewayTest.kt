package com.buct.course.login

import com.buct.course.toolbox.finance.financeCallback
import com.buct.course.toolbox.finance.financeJump
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class BuctGatewayTest {
    private val vpn = BuctWebVpn
    private val business = "https://cwcx.buct.edu.cn/api-zhcx/list".toHttpUrl()

    @Test fun handshakeInterruptionIsDifferentFromFailedCertificateValidation() {
        val interrupted = javax.net.ssl.SSLHandshakeException("closed").apply { initCause(java.io.EOFException()) }
        val rejected = javax.net.ssl.SSLHandshakeException("rejected").apply { initCause(java.security.cert.CertificateException()) }
        assertTrue(vpn.isDirectNetworkFailure(interrupted))
        assertFalse(vpn.isDirectNetworkFailure(rejected))
        assertFalse(vpn.isDirectNetworkFailure(javax.net.ssl.SSLPeerUnverifiedException("host")))
        assertFalse(vpn.isDirectNetworkFailure(java.io.EOFException()))
    }

    private fun redirect(location: String) = Response.Builder()
        .request(Request.Builder().url(vpn.toVpnUrl(business)).build())
        .code(302).message("Found").protocol(Protocol.HTTP_1_1)
        .header("Location", location).body("".toResponseBody()).build()

    @Test fun distinguishesGatewayAndBusinessLogin() {
        assertTrue(vpn.isVpnLoginRedirect(redirect("//w.buct.edu.cn/login?cas_login=true")))
        assertTrue(vpn.isVpnLoginRedirect(redirect("/wengine-vpn/login")))
        assertTrue(vpn.isVpnLoginRedirect(redirect("https://sidportal.buct.edu.cn/login?service=https%3A%2F%2Fw.buct.edu.cn%2Flogin")))
        assertFalse(vpn.isVpnLoginRedirect(redirect("/login")))
        assertFalse(vpn.isVpnLoginRedirect(redirect("https://sidportal.buct.edu.cn/login?service=https://cwcx.buct.edu.cn/login")))
        assertFalse(vpn.isVpnLoginRedirect(redirect("https://sidportal.buct.edu.cn/login?service=https://example.org/w.buct.edu.cn")))
    }

    @Test fun gatewayKeepsBusinessSessionOnlyForRequestOwner() {
        val head = "JSESSIONID=one==; JSESSIONID=two; refresh=skip; _zte_cid_=skip; ${BuctWebVpn.VPN_COOKIE_NAME}=skip"
        assertEquals(mapOf("JSESSIONID" to "one=="), vpn.gatewayCookies(head, vpn.owner()))
        assertTrue(vpn.gatewayCookies(head, vpn.owner() + "-other").isEmpty())
        assertTrue(vpn.gatewayCookies("<form action='login'>; JSESSIONID=bad", vpn.owner()).isEmpty())
        assertTrue(vpn.gatewayCookies("invalid name=bad; sid=no\r\nx", vpn.owner()).isEmpty())
    }

    @Test fun callbackMustBelongToTheHttpsFinanceService() {
        val cas = "https://cwmh.buct.edu.cn/dlpt/caslogin.aspx?ticket=sample"
        assertEquals(cas, financeCallback("/dlpt/caslogin.aspx?ticket=sample"))
        assertEquals(cas, financeCallback(vpn.toVpnUrl(cas.toHttpUrl()).toString()))
        assertNull(financeCallback(cas.replace("https:", "http:")))
        assertNull(financeCallback(cas.replace(".cn/", ".cn.other.test/")))
        assertNull(financeCallback("/login?ticket=sample"))
        assertNull(financeCallback("/dlpt/caslogin.aspx"))
    }

    @Test fun rootRelativeGatewayAndBusinessLinksResolveAgainstDifferentOrigins() {
        val gateway = vpn.toVpnUrl(business)
        val path = gateway.encodedPath
        val portal = "https://cwmh.buct.edu.cn/dlpt/Newindex.aspx".toHttpUrl()
        assertEquals(business, vpn.businessLocation(portal, path))
        assertEquals(business, vpn.businessLocation(portal, gateway.toString()))
        assertEquals(portal.resolve("jump.aspx?sysid=yssb"), vpn.businessLocation(portal, "jump.aspx?sysid=yssb"))
        val login = "https://sidportal.buct.edu.cn/login".toHttpUrl()
        val viaGateway = vpn.toVpnUrl(login).newBuilder().addQueryParameter("service", gateway.toString()).build()
        assertFalse(vpn.isVpnLoginRedirect(redirect(viaGateway.toString())))
        val gatewayLogin = vpn.toVpnUrl(login).newBuilder().addQueryParameter("service", "https://w.buct.edu.cn/login").build()
        assertTrue(vpn.isVpnLoginRedirect(redirect(gatewayLogin.toString().removePrefix(vpn.VPN_BASE))))
    }

    @Test fun financeJumpPreservesEncodedAndLiteralPlusWithoutDoubleDecoding() {
        val base = "https://cwcx.buct.edu.cn/gxzhcxzhb/login"
        val link = "$base?iCypt=a%2Bb+c%2F%3D&iStamp=%252B%3D".toHttpUrl()
        assertEquals("a+b+c/=" to "%2B=", financeJump(link))
        assertEquals(financeJump(link), financeJump(vpn.businessLocation(business, vpn.toVpnUrl(link).toString())!!))
        assertNull(financeJump(link.newBuilder().host("other.buct.edu.cn").build()))
        assertNull(financeJump(link.newBuilder().scheme("http").build()))
        assertNull(financeJump(link.newBuilder().addQueryParameter("iStamp", "other").build()))
        assertNull(financeJump("$base?notiCypt=a&iStamp=b".toHttpUrl()))
    }

    @Test fun gatewayCasCallbackAndBusinessLoginStayDistinct() {
        val cas = "https://cwmh.buct.edu.cn/dlpt/caslogin.aspx?ticket=test".toHttpUrl()
        assertEquals(cas.toString(), financeCallback(vpn.toVpnUrl(cas).toString().removePrefix(vpn.VPN_BASE)))
        val html = redirect("/").newBuilder().code(200).header("Content-Type", "text/html")
            .body("<html>WebVPN<form><input name=\"password\"></form></html>".toResponseBody()).build()
        assertTrue(vpn.isVpnLoginRedirect(html))
        assertFalse(vpn.isVpnLoginRedirect(html.newBuilder().body("<html>财务查询系统</html>".toResponseBody()).build()))
    }

    @Test fun networkChangesAndTimeoutsInvalidateTheRouteWithoutSharingSessions() {
        var clock = 0L
        val routes = CampusRoutes { clock }
        val wifi = CampusRoutes.Network(101)
        val mobile = CampusRoutes.Network(102, true)
        val merchant = "cwmh.buct.edu.cn"
        assertEquals(CampusRoutes.Path.PROBE, routes.route(merchant, wifi))
        routes.record(merchant, wifi, CampusRoutes.Path.VPN)
        assertEquals(CampusRoutes.Path.VPN, routes.route(business.host, wifi))
        assertEquals(CampusRoutes.Path.PROBE, routes.route("jwglxt.buct.edu.cn", wifi))
        assertEquals(CampusRoutes.Path.PROBE, routes.route("i.buct.edu.cn", wifi))
        clock = 300_000
        assertEquals(CampusRoutes.Path.PROBE, routes.route(business.host, wifi))
        assertEquals(CampusRoutes.Path.VPN, routes.route(merchant, mobile))
        assertEquals(CampusRoutes.Path.PROBE, routes.route("sidportal.buct.edu.cn", mobile))
        assertEquals(CampusRoutes.Path.PROBE, routes.route("gmis.buct.edu.cn", mobile))
        routes.record(merchant, mobile, CampusRoutes.Path.PROBE)
        assertEquals(CampusRoutes.Path.PROBE, routes.route(merchant, mobile))
        clock += 30_000
        assertEquals(CampusRoutes.Path.VPN, routes.route(merchant, mobile))
        routes.record(merchant, mobile, CampusRoutes.Path.VPN)
        assertEquals(CampusRoutes.Path.PROBE, routes.route(business.host, wifi))
    }

    @Test fun workingDirectServiceRemainsDirectWhenItsCompanionNeedsVpn() {
        val routes = CampusRoutes { 1L }
        val wifi = CampusRoutes.Network(123)
        routes.record(business.host, wifi, CampusRoutes.Path.DIRECT)
        routes.record("cwmh.buct.edu.cn", wifi, CampusRoutes.Path.VPN)
        assertEquals(CampusRoutes.Path.DIRECT, routes.route(business.host, wifi))
        routes.record("eapi.buct.edu.cn", wifi, CampusRoutes.Path.VPN)
        assertEquals(CampusRoutes.Path.VPN, routes.route("scs.buct.edu.cn", wifi))
        assertEquals(CampusRoutes.Path.PROBE, routes.route("scs.buct.edu.cn", CampusRoutes.Network(456)))
    }

    @Test fun originalBusinessAddressRoundTripsWithoutLosingQuery() {
        val original = "https://gmis.buct.edu.cn:8443/portal?a=%2B%3D&b=1#anchor".toHttpUrl()
        assertEquals(original, vpn.fromVpnUrl(vpn.toVpnUrl(original)))
        assertNull(vpn.fromVpnUrl(business))
        assertFalse(vpn.isCampusOnlyHost("cwcx.buct.edu.cn.other.test"))
    }
}
