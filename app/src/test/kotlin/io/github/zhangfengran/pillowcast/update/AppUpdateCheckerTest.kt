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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun `parses GitHub latest release json with apk asset`() {
        val sample = """
            {
              "tag_name": "v1.1.0",
              "name": "PillowCast v1.1.0",
              "body": "- 修复解析稳定性\n- 优化助眠定时排版",
              "html_url": "https://github.com/ZhangFengran/PillowCast/releases/tag/v1.1.0",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://example.com/checksums.txt"
                },
                {
                  "name": "PillowCast-v1.1.0-release.apk",
                  "browser_download_url": "https://example.com/PillowCast-v1.1.0-release.apk"
                }
              ]
            }
        """.trimIndent()

        val info = AppUpdateChecker.parseReleaseJson(sample)
        assertNotNull(info)
        assertEquals("v1.1.0", info!!.tagName)
        assertEquals("1.1.0", info.versionName)
        assertEquals("PillowCast v1.1.0", info.releaseName)
        assertEquals("https://example.com/PillowCast-v1.1.0-release.apk", info.apkDownloadUrl)
    }
}
