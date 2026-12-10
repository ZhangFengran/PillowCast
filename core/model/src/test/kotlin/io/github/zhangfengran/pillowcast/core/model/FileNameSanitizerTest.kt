/*
 * 枕边声 (PillowCast)
 * Copyright (C) 2026 ZhangFengran
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package io.github.zhangfengran.pillowcast.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNameSanitizerTest {

    @Test
    fun `removes hashtags illegal chars and newlines`() {
        val input = "睡前故事：第12集/夜深了*?\n#助眠 #故事大王  <完整版>"
        val result = FileNameSanitizer.sanitize(input)
        assertEquals("睡前故事：第12集 夜深了 完整版", result)
    }

    @Test
    fun `truncates long filename to 80 chars`() {
        val longTitle = "啊".repeat(120)
        val result = FileNameSanitizer.sanitize(longTitle)
        assertTrue(result.length <= 80)
    }

    @Test
    fun `returns fallback when only hashtags and symbols`() {
        val input = "#助眠 #白噪音 /:*?"
        val result = FileNameSanitizer.sanitize(input, fallback = "音频_01")
        assertEquals("音频_01", result)
    }

    @Test
    fun `formats single track and collection track filenames`() {
        assertEquals(
            "故事君 - 夜雨听书.m4a",
            FileNameSanitizer.buildSingleTrackFileName("故事君", "夜雨听书 #助眠"),
        )
        assertEquals(
            "012 - 第十二回.m4a",
            FileNameSanitizer.buildCollectionTrackFileName(12, "第十二回 #有声书"),
        )
    }

    @Test
    fun `playback speed steps cover 0_5 to 2_0 in 16 steps`() {
        assertEquals(16, PlaybackSpeedPresets.STEPS.size)
        assertEquals(0.5f, PlaybackSpeedPresets.STEPS.first(), 0.001f)
        assertEquals(2.0f, PlaybackSpeedPresets.STEPS.last(), 0.001f)
    }
}
