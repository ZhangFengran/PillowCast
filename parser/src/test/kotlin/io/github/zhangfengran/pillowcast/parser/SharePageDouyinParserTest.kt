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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SharePageDouyinParserTest {

    private lateinit var server: MockWebServer
    private lateinit var parser: SharePageDouyinParser

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        parser = SharePageDouyinParser(
            httpClient = OkHttpClient(),
            shareBaseUrl = server.url("/").toString(),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parses video router data removes watermark and extracts mix info`() = runTest {
        val html = """
            <html><head><script>
            window._ROUTER_DATA = {
              "loaderData": {
                "video_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [{
                      "aweme_id": "7345678901234567890",
                      "desc": "深夜故事第12集 #助眠",
                      "create_time": 1700000000,
                      "author": {
                        "nickname": "枕边说书人",
                        "avatar_thumb": { "url_list": ["https://cdn.example.com/avatar.jpg"] }
                      },
                      "video": {
                        "duration": 185000,
                        "cover": { "url_list": ["https://cdn.example.com/cover.jpg"] },
                        "play_addr": { "url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=abc"] }
                      },
                      "music": {
                        "play_url": { "url_list": ["https://cdn.example.com/bgm.mp3"] }
                      },
                      "mix_info": {
                        "mix_id": "7999999999999",
                        "mix_name": "晚安奇谈",
                        "statis": { "current_episode": 12, "updated_to_episode": 40 }
                      }
                    }]
                  }
                }
              }
            };
            </script></head></html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val parsed = parser.parseVideo("7345678901234567890")
        assertEquals("7345678901234567890", parsed.awemeId)
        assertEquals("深夜故事第12集 #助眠", parsed.title)
        assertEquals("枕边说书人", parsed.author)
        assertEquals(185000L, parsed.durationMs)
        assertEquals("https://aweme.snssdk.com/aweme/v1/play/?video_id=abc", parsed.videoUrl)
        assertEquals("https://cdn.example.com/bgm.mp3", parsed.fallbackMusicUrl)
        assertFalse(parsed.isBackgroundMusicOnly)
        assertNotNull(parsed.mixInfo)
        assertEquals("晚安奇谈", parsed.mixInfo?.name)
        assertEquals(12, parsed.mixInfo?.currentEpisode)
        assertEquals(40, parsed.mixInfo?.totalEpisodes)
    }

    @Test(expected = VideoUnavailableException::class)
    fun `throws VideoUnavailableException when video is filtered`() = runTest {
        val html = """
            <html><script>
            window._ROUTER_DATA = {
              "loaderData": {
                "video_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [],
                    "filter_list": [{ "aweme_id": "123", "filter_reason": "status_deleted" }]
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(html))

        parser.parseVideo("123")
    }

    @Test
    fun `handles photo note with fallback music only`() = runTest {
        val html = """
            <html><script>
            window._ROUTER_DATA = {
              "loaderData": {
                "note_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [{
                      "aweme_id": "7001122334455667788",
                      "desc": "晚安图文",
                      "author": { "nickname": "静夜" },
                      "images": [{ "url_list": ["https://cdn.example.com/pic1.jpg"] }],
                      "music": {
                        "duration": 65,
                        "play_url": { "url_list": ["https://cdn.example.com/music.mp3"] }
                      }
                    }]
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(html))

        val parsed = parser.parseVideo("7001122334455667788", isNote = true)
        assertTrue(parsed.isNote)
        assertTrue(parsed.isBackgroundMusicOnly)
        assertEquals("https://cdn.example.com/music.mp3", parsed.fallbackMusicUrl)
        assertEquals(65000L, parsed.durationMs)
    }

    @Test
    fun `parses aweme_detail json payload from web api response`() {
        val apiJson = """
            {
              "status_code": 0,
              "aweme_detail": {
                "aweme_id": "7555111222333444",
                "desc": "晚安雨声故事",
                "author": { "nickname": "雨夜电台" },
                "video": {
                  "duration": 240000,
                  "play_addr": { "url_list": ["https://v26-web.douyinvod.com/playwm/abc.mp4"] },
                  "cover": { "url_list": ["https://p3.douyinpic.com/cover.jpg"] }
                }
              }
            }
        """.trimIndent()

        val parsed = AwemeJsonParser.tryParseFromJsonString(apiJson)
        assertNotNull(parsed)
        assertEquals("7555111222333444", parsed?.awemeId)
        assertEquals("晚安雨声故事", parsed?.title)
        assertEquals("雨夜电台", parsed?.author)
        assertEquals("https://v26-web.douyinvod.com/play/abc.mp4", parsed?.videoUrl)
    }

    @Test
    fun `retries once with guest ttwid cookie when first response has shell router data only`() = runTest {
        val shellHtml = """
            <html><script>
            window._ROUTER_DATA = {"loaderData":{"video_(id)/page":{"itemId":"7694497336081066161"}}};
            </script></html>
        """.trimIndent()
        val fullHtml = """
            <html><script>
            window._ROUTER_DATA = {
              "loaderData": {
                "video_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [{
                      "aweme_id": "7694497336081066161",
                      "desc": "实测视频",
                      "author": { "nickname": "测试作者" },
                      "video": {
                        "duration": 17000,
                        "play_addr": { "url_list": ["https://aweme.snssdk.com/aweme/v1/playwm/?video_id=xyz"] }
                      }
                    }]
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "ttwid=guest_token_123; Path=/")
                .setBody(shellHtml),
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(fullHtml))

        val parsed = parser.parseVideo("7694497336081066161")
        assertEquals("7694497336081066161", parsed.awemeId)
        assertEquals("实测视频", parsed.title)
        assertEquals("https://aweme.snssdk.com/aweme/v1/play/?video_id=xyz", parsed.videoUrl)

        server.takeRequest()
        val secondReq = server.takeRequest()
        assertTrue(secondReq.getHeader("Cookie").orEmpty().contains("ttwid=guest_token_123"))
    }
}
