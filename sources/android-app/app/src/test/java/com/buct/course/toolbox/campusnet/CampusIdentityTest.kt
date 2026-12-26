package com.buct.course.toolbox.campusnet

import com.buct.course.login.BuctWebVpn
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CampusIdentityTest {
    @Test fun onlyTheCurrentStudentCanBeDisplayed() {
        assertTrue(CampusNetParser.belongsTo(" 001@buct.edu.cn ", "001", "another"))
        assertTrue(CampusNetParser.belongsTo("abc", "", "ABC"))
        for (wrong in listOf("", "null", "another", "0010", "01", "001@other.example")) {
            assertFalse(CampusNetParser.belongsTo(wrong, "001", "another"))
        }
        assertFalse(CampusNetParser.belongsTo("", "", ""))
    }

    @Test fun neverRouteAnExitIpQueryViaWebVpn() {
        assertFalse(BuctWebVpn.isCampusOnlyHost("tree.buct.edu.cn"))
        for (base in listOf("http://tree.buct.edu.cn:8800", "https://tree.buct.edu.cn")) {
            assertFalse(BuctWebVpn.isCampusOnlyUrl("$base/cgi-bin/rad_user_info".toHttpUrl()))
        }
        assertTrue(BuctWebVpn.isNetworkSelfService("http://tree.buct.edu.cn:8800/home".toHttpUrl()))
        assertFalse(BuctWebVpn.isNetworkSelfService("http://tree.buct.edu.cn.evil:8800/home".toHttpUrl()))
    }

    @Test fun unrecognizedOrOfflineResponsesNeverSurfaceUserData() {
        val status = CampusNetParser.parse("""abc({"error":"unexpected private text","user_name":"stranger","online_ip":"other"})""")
        assertFalse(status.online)
        assertTrue(status.onlineIp.isBlank() && status.username.isBlank())
        assertFalse(status.note.contains("private"))
    }

    private val html = """
        <ul><li class="list-group-item"><label>账号：</label>001</li>
        <li class="list-group-item"><label>电子钱包</label>￥10.50 <a>充值</a></li></ul>
        <div id="w1-container"><table><tbody><tr><td colspan="5">没有记录</td></tr></tbody></table></div>
        <div id="w3-container"><table><tbody><tr>
        <td data-col-seq="1">示例套餐</td><td data-col-seq="2">月付</td>
        <td data-col-seq="3">2.3 GB</td><td data-col-seq="4">7 小时</td>
        <td data-col-seq="7">10 元</td></tr></tbody></table></div>
    """

    @Test fun accountUsageCanBeReadEvenWhenNoDevicesAreOnline() {
        val status = CampusSelfService.parse(html, "001", "")
        assertTrue(status.selfService)
        assertFalse(status.online)
        assertEquals(0, status.onlineDeviceTotal)
        assertEquals("2.3 GB", status.trafficText)
        assertEquals("7 小时", status.durationText)
        assertEquals(10.5, status.walletYuan!!, 0.01)
        assertEquals(10.0, status.balanceYuan!!, 0.01)
        assertEquals(status, CampusNetStatus.fromJson(status.toJson()))
    }

    @Test fun staleGatewayAndMissingOwnerNeverYieldAccountData() {
        for (page in listOf(html.replace("001", "002"), html.replace("账号：", "流水号："),
                html + "<div>账号：002</div>")) {
            assertThrows(CampusSelfService.Unverified::class.java) { CampusSelfService.parse(page, "001", "") }
        }
        assertThrows(CampusSelfService.LoginRequired::class.java) {
            CampusSelfService.parse("<form><input type='password'></form>", "001", "")
        }
    }

    @Test fun nativeLoginFormParsesCsrfPublicKeyAndCaptcha() {
        val page = """
            <form id="login-form" action="/login" method="post">
              <input type="hidden" name="_csrf-8800" value="csrf-value">
              <input type="hidden" id="public" value="-----BEGIN PUBLIC KEY-----
              AAAA
              -----END PUBLIC KEY-----">
              <input type="text" name="LoginForm[username]">
              <input type="password" name="LoginForm[password]">
              <input type="text" name="LoginForm[verifyCode]">
              <img id="loginform-verifycode-image" src="/site/captcha?v=1" alt="">
            </form>
        """.trimIndent()
        val form = CampusSelfService.parseLoginPage(page)
        assertNotNull(form)
        assertEquals("_csrf-8800", form!!.csrfName)
        assertEquals("csrf-value", form.csrfToken)
        assertTrue(form.publicKey.contains("BEGIN PUBLIC KEY"))
        assertEquals("/site/captcha?v=1", form.captchaSrc)
        assertNull(CampusSelfService.parseLoginPage("<form></form>"))
        assertTrue(BuctWebVpn.isNetworkSelfService("http://tree.buct.edu.cn:8800/site/captcha?v=1".toHttpUrl()))
        assertFalse(BuctWebVpn.isNetworkSelfService("http://tree.buct.edu.cn:8800/site/other".toHttpUrl()))
    }

    @Test fun passwordUsesTheSameRsaEncryptionAsTheLoginPage() {
        val pair = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            java.util.Base64.getEncoder().encodeToString(pair.public.encoded) +
            "\n-----END PUBLIC KEY-----"
        val encrypted = CampusSelfService.encryptPassword(pem, "secret-password")
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, pair.private)
        assertEquals("secret-password", String(cipher.doFinal(java.util.Base64.getDecoder().decode(encrypted))))
    }

    @Test fun vpnRewrittenCaptchaLinkResolvesBackToSelfService() {
        val hex = BuctWebVpn.encryptHost("tree.buct.edu.cn")
        val resolved = CampusSelfService.resolveLoginUrl("/http-8800/$hex/site/captcha?v=123")
        assertEquals("http://tree.buct.edu.cn:8800/site/captcha?v=123", resolved.toString())
        assertTrue(BuctWebVpn.isCampusOnlyUrl(resolved!!))
        // 非自服务工作机（加密主机不一致）的网关链接不被接受
        assertNull(CampusSelfService.resolveLoginUrl("/http-8800/${hex}00/site/captcha"))
    }
}
