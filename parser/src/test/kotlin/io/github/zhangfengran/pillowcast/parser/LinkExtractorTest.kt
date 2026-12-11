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

import io.github.zhangfengran.pillowcast.core.model.ParsedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkExtractorTest {

    @Test
    fun `extracts short link from messy douyin share text with emojis`() {
        val shareText = "7.43 复制打开抖音，看看【某某的作品】🌙睡前故事第12集 # 助眠 ... https://v.douyin.com/iAbCdEf/ Kvs:/ 05/21 a@B.go"
        val link = LinkExtractor.extract(shareText)
        assertTrue(link is ParsedLink.ShortLink)
        assertEquals("https://v.douyin.com/iAbCdEf/", link?.rawUrl)
    }

    @Test
    fun `extracts video id from web and share links`() {
        val web = LinkExtractor.extract("看看这个 https://www.douyin.com/video/7345678901234567890")
        assertEquals(ParsedLink.VideoLink("https://www.douyin.com/video/7345678901234567890", "7345678901234567890"), web)

        val share = LinkExtractor.extract("https://www.iesdouyin.com/share/video/7345678901234567890/?region=CN")
        assertEquals("7345678901234567890", (share as ParsedLink.VideoLink).awemeId)
    }

    @Test
    fun `extracts modal_id from query string`() {
        val link = LinkExtractor.extract("https://www.douyin.com/jingxuan?modal_id=7112233445566778899&foo=bar")
        assertTrue(link is ParsedLink.VideoLink)
        assertEquals("7112233445566778899", (link as ParsedLink.VideoLink).awemeId)
    }

    @Test
    fun `extracts note collection and user links`() {
        val note = LinkExtractor.extract("https://www.douyin.com/note/7001122334455667788")
        assertEquals("7001122334455667788", (note as ParsedLink.NoteLink).awemeId)

        val mix = LinkExtractor.extract("https://www.douyin.com/collection/7223344556677889900")
        assertEquals("7223344556677889900", (mix as ParsedLink.CollectionLink).mixId)

        val mixWithModal = LinkExtractor.extract("https://www.douyin.com/collection/7672267556799678464?modal_id=7234452661888683325")
        assertEquals("7672267556799678464", (mixWithModal as ParsedLink.CollectionLink).mixId)

        val user = LinkExtractor.extract("https://www.douyin.com/user/MS4wLjABAAAA_test_uid")
        assertEquals("MS4wLjABAAAA_test_uid", (user as ParsedLink.UserLink).secUid)

        val shareUser = LinkExtractor.extract("https://www.iesdouyin.com/share/user/MS4wLjABAAAA_mobile_uid?from=share")
        assertEquals("MS4wLjABAAAA_mobile_uid", (shareUser as ParsedLink.UserLink).secUid)
    }

    @Test
    fun `returns null for non-douyin or invalid text`() {
        assertNull(LinkExtractor.extract("没有链接的普通文本"))
        assertNull(LinkExtractor.extract("https://example.com/video/123456"))
    }
}
