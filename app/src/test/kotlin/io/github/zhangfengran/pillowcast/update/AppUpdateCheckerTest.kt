/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.update

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun `semver comparison detects newer versions accurately`() {
        assertTrue(AppUpdateChecker.isNewerVersion("v1.0.1", "1.0.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.2.0", "1.1.9"))
        assertTrue(AppUpdateChecker.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(AppUpdateChecker.isNewerVersion("1.0.0.1", "1.0.0"))

        assertFalse(AppUpdateChecker.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.9.9", "1.0.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("v1.0.0-beta.1", "1.0.0"))
    }

    @Test
    fun `parses GitHub latest release json and prefers release apk over debug apk`() {
        val sample = """
            {
              "tag_name": "v1.1.0",
              "name": "PillowCast v1.1.0",
              "body": "- 修复解析稳定性\n- 优化助眠定时排版",
              "html_url": "https://github.com/ZhangFengran/PillowCast/releases/tag/v1.1.0",
              "assets": [
                {
                  "name": "PillowCast-debug.apk",
                  "browser_download_url": "https://example.com/PillowCast-debug.apk"
                },
                {
                  "name": "PillowCast-release.apk",
                  "browser_download_url": "https://example.com/PillowCast-release.apk"
                },
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://example.com/checksums.txt"
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseReleaseJson(sample)
        assertNotNull(info)
        assertEquals("v1.1.0", info!!.tagName)
        assertEquals("1.1.0", info.versionName)
        assertEquals("PillowCast v1.1.0", info.releaseName)
        assertEquals("https://example.com/PillowCast-release.apk", info.apkDownloadUrl)
    }

    @Test
    fun `extractTagFromReleaseUrl parses tag and ignores non-tag redirect`() {
        assertEquals(
            "v1.1.0",
            AppUpdateChecker.extractTagFromReleaseUrl(
                "https://github.com/ZhangFengran/PillowCast/releases/tag/v1.1.0",
            ),
        )
        assertEquals(
            "v1.2.3",
            AppUpdateChecker.extractTagFromReleaseUrl(
                "https://github.com/ZhangFengran/PillowCast/releases/tag/v1.2.3?tab=notes",
            ),
        )
        assertNull(
            AppUpdateChecker.extractTagFromReleaseUrl(
                "https://github.com/ZhangFengran/PillowCast/releases",
            ),
        )
    }

    @Test
    fun `extractPreferredApkFromExpandedHtml prefers release apk`() {
        val html = """
            <ul>
              <li><a href="/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-debug.apk">debug</a></li>
              <li><a href="/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-release.apk">release</a></li>
            </ul>
        """.trimIndent()

        assertEquals(
            "https://github.com/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-release.apk",
            AppUpdateChecker.extractPreferredApkFromExpandedHtml(html),
        )
    }

    @Test
    fun `falls back to GitHub web redirect when API returns HTTP 403 rate limit`() = runBlocking {
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                when {
                    url.startsWith("https://api.github.com/") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("rate limit exceeded")
                        .body("""{"message":"API rate limit exceeded"}""".toResponseBody("application/json".toMediaType()))
                        .build()

                    url.endsWith("/releases/latest") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://github.com/ZhangFengran/PillowCast/releases/tag/v1.1.0")
                        .body("".toResponseBody("text/html".toMediaType()))
                        .build()

                    url.contains("/releases/expanded_assets/v1.1.0") -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            """<a href="/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-debug.apk">d</a>
                               <a href="/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-release.apk">r</a>"""
                                .toResponseBody("text/html".toMediaType()),
                        )
                        .build()

                    else -> error("Unexpected URL: $url")
                }
            }
            .build()

        val checker = AppUpdateChecker(mockClient)
        val result = checker.checkLatestRelease(currentVersion = "1.0.0")

        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val available = result as UpdateCheckResult.UpdateAvailable
        assertEquals("v1.1.0", available.release.tagName)
        assertEquals("1.1.0", available.release.versionName)
        assertEquals(
            "https://github.com/ZhangFengran/PillowCast/releases/download/v1.1.0/PillowCast-release.apk",
            available.release.apkDownloadUrl,
        )

        val upToDate = checker.checkLatestRelease(currentVersion = "1.1.0")
        assertTrue(upToDate is UpdateCheckResult.UpToDate)
    }
}
