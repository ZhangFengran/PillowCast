/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.parser

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BilibiliAuthManagerTest {

    private lateinit var server: MockWebServer
    private lateinit var authManager: BilibiliAuthManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val baseUrl = server.url("/").toString().trimEnd('/')
        authManager = BilibiliAuthManager(
            httpClient = OkHttpClient(),
            passportBaseUrl = baseUrl,
            apiBaseUrl = baseUrl,
            webBaseUrl = baseUrl,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `generateQrCode returns url and key`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"code":0,"data":{"url":"https://passport.bilibili.com/h5-app/passport/login/scan?navhide=1&qrcode_key=abc123","qrcode_key":"abc123"}}"""),
        )

        val qr = authManager.generateQrCode()
        assertEquals("abc123", qr.qrcodeKey)
        assertTrue(qr.url.contains("qrcode_key=abc123"))
    }

    @Test
    fun `pollQrCode handles waiting, scanned, expired, and success with cookies`() = runTest {
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"code":86101,"message":"未扫码"}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"code":86090,"message":"已扫码未确认"}}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"code":86038,"message":"二维码已失效"}}"""))
        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "SESSDATA=sess_abc; Path=/; Domain=.bilibili.com; HttpOnly")
                .addHeader("Set-Cookie", "bili_jct=csrf_123; Path=/; Domain=.bilibili.com")
                .addHeader("Set-Cookie", "DedeUserID=42; Path=/; Domain=.bilibili.com")
                .setBody("""{"code":0,"data":{"code":0,"url":"https://www.bilibili.com?DedeUserID=42&SESSDATA=sess_abc&bili_jct=csrf_123","refresh_token":"rt_initial_xyz"}}"""),
        )

        assertTrue(authManager.pollQrCode("k1") is BilibiliQrPollState.WaitingForScan)
        assertTrue(authManager.pollQrCode("k1") is BilibiliQrPollState.ScannedWaitingConfirm)
        assertTrue(authManager.pollQrCode("k1") is BilibiliQrPollState.Expired)

        val success = authManager.pollQrCode("k1") as BilibiliQrPollState.Success
        assertEquals("rt_initial_xyz", success.refreshToken)
        assertEquals("sess_abc", BilibiliAuthManager.extractCookieValue(success.cookieHeader, "SESSDATA"))
        assertEquals("csrf_123", BilibiliAuthManager.extractCookieValue(success.cookieHeader, "bili_jct"))
        assertEquals("42", BilibiliAuthManager.extractCookieValue(success.cookieHeader, "DedeUserID"))
    }

    @Test
    fun `validateSession parses logged-in profile and rejects anonymous`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"isLogin":true,"mid":179444595,"uname":"枕边测试","face":"//i0.hdslb.com/bfs/face/test.jpg"}}""",
            ),
        )
        val profile = authManager.validateSession("SESSDATA=abc; bili_jct=def")
        assertTrue(profile.isLoggedIn)
        assertEquals(179444595L, profile.userId)
        assertEquals("枕边测试", profile.nickname)
        assertEquals("https://i0.hdslb.com/bfs/face/test.jpg", profile.avatarUrl)

        val noCookie = authManager.validateSession("buvid3=only_anon")
        assertFalse(noCookie.isLoggedIn)
    }

    @Test
    fun `computeCorrespondPath produces 256-char lowercase hex with official RSA-1024 key`() {
        val hex = BilibiliAuthManager.computeCorrespondPath(1730000000000L)
        // RSA-1024 ciphertext is 128 bytes = 256 lowercase hex characters
        assertEquals(256, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `extractRefreshCsrfFromHtml extracts token from 1-name div`() {
        val html = """<html><body><div id="1-name">deadbeef12345678</div></body></html>"""
        assertEquals("deadbeef12345678", BilibiliAuthManager.extractRefreshCsrfFromHtml(html))
    }

    @Test
    fun `checkAndRefreshCookie returns StillValid when refresh is false`() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"code":0,"data":{"refresh":false,"timestamp":1730000000000}}"""),
        )
        val outcome = authManager.checkAndRefreshCookie(
            cookieHeader = "SESSDATA=old_sess; bili_jct=old_csrf",
            refreshToken = "old_rt",
        )
        assertEquals(BilibiliRefreshOutcome.StillValid, outcome)
    }

    @Test
    fun `checkAndRefreshCookie performs full 4-step refresh and confirmation`() = runTest {
        // 1. /x/passport-login/web/cookie/info -> refresh=true
        server.enqueue(
            MockResponse().setBody("""{"code":0,"data":{"refresh":true,"timestamp":1730000000000}}"""),
        )
        // 2. /correspond/1/<hex> -> HTML with refresh_csrf
        server.enqueue(
            MockResponse().setBody("""<html><body><div id="1-name">csrf_from_correspond</div></body></html>"""),
        )
        // 3. /x/passport-login/web/cookie/refresh -> new cookies & new refresh_token
        server.enqueue(
            MockResponse()
                .addHeader("Set-Cookie", "SESSDATA=new_sess_999; Path=/; HttpOnly")
                .addHeader("Set-Cookie", "bili_jct=new_csrf_999; Path=/")
                .setBody("""{"code":0,"data":{"status":0,"refresh_token":"new_rt_999"}}"""),
        )
        // 4. /x/passport-login/web/confirm/refresh -> ok
        server.enqueue(MockResponse().setBody("""{"code":0,"message":"0"}"""))

        val outcome = authManager.checkAndRefreshCookie(
            cookieHeader = "SESSDATA=old_sess; bili_jct=old_csrf; DedeUserID=42",
            refreshToken = "old_rt",
        )

        val refreshed = outcome as BilibiliRefreshOutcome.Refreshed
        assertEquals("new_rt_999", refreshed.refreshToken)
        assertEquals("new_sess_999", BilibiliAuthManager.extractCookieValue(refreshed.cookieHeader, "SESSDATA"))
        assertEquals("new_csrf_999", BilibiliAuthManager.extractCookieValue(refreshed.cookieHeader, "bili_jct"))
        assertEquals("42", BilibiliAuthManager.extractCookieValue(refreshed.cookieHeader, "DedeUserID"))

        // Verify all 4 requests were executed in order with expected paths/bodies
        val r1 = server.takeRequest()
        assertTrue(r1.path!!.startsWith("/x/passport-login/web/cookie/info"))
        val r2 = server.takeRequest()
        assertTrue(r2.path!!.startsWith("/correspond/1/"))
        val r3 = server.takeRequest()
        assertEquals("/x/passport-login/web/cookie/refresh", r3.path)
        val r3Body = r3.body.readUtf8()
        assertTrue(r3Body.contains("refresh_csrf=csrf_from_correspond"))
        assertTrue(r3Body.contains("refresh_token=old_rt"))
        val r4 = server.takeRequest()
        assertEquals("/x/passport-login/web/confirm/refresh", r4.path)
        val r4Body = r4.body.readUtf8()
        assertTrue(r4Body.contains("csrf=new_csrf_999"))
        assertTrue(r4Body.contains("refresh_token=old_rt"))
    }
}
