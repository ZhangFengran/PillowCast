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

import io.github.zhangfengran.pillowcast.core.model.ParseResult
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MixParserTest {

    private lateinit var server: MockWebServer
    private lateinit var parser: SharePageDouyinParser

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        parser = SharePageDouyinParser(
            httpClient = OkHttpClient(),
            shareBaseUrl = server.url("/").toString(),
            pageDelayRangeMs = 0L..0L,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `paginates deduplicates and sorts mix episodes by episode number`() = runTest {
        // Warm-up HTML response + mix detail response
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html></html>"))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"status_code":0,"mix_info":{"mix_id":"999","mix_name":"午夜怪谈","statis":{"updated_to_episode":3}}}""",
            ),
        )

        // Page 1 (out-of-order episodes 2 and 1, has_more = true)
        val page1 = """
            {
              "has_more": true,
              "cursor": 2,
              "aweme_list": [
                {
                  "aweme_id": "ep_2",
                  "desc": "第二集 迷雾",
                  "create_time": 1700000200,
                  "author": { "nickname": "深夜说书" },
                  "video": { "duration": 180000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/2.mp4"] } },
                  "mix_info": { "mix_id": "999", "mix_name": "午夜怪谈", "statis": { "current_episode": 2, "updated_to_episode": 3 } }
                },
                {
                  "aweme_id": "ep_1",
                  "desc": "第一集 开篇",
                  "create_time": 1700000100,
                  "author": { "nickname": "深夜说书" },
                  "video": { "duration": 150000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/1.mp4"] } },
                  "mix_info": { "mix_id": "999", "mix_name": "午夜怪谈", "statis": { "current_episode": 1, "updated_to_episode": 3 } }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(page1))

        // Page 2 (includes duplicate ep_2 + new ep_3, has_more = false)
        val page2 = """
            {
              "has_more": false,
              "cursor": 3,
              "aweme_list": [
                {
                  "aweme_id": "ep_2",
                  "desc": "第二集 迷雾",
                  "create_time": 1700000200,
                  "author": { "nickname": "深夜说书" },
                  "video": { "duration": 180000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/2.mp4"] } },
                  "mix_info": { "mix_id": "999", "mix_name": "午夜怪谈", "statis": { "current_episode": 2, "updated_to_episode": 3 } }
                },
                {
                  "aweme_id": "ep_3",
                  "desc": "第三集 尾声",
                  "create_time": 1700000300,
                  "author": { "nickname": "深夜说书" },
                  "video": { "duration": 210000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/3.mp4"] } },
                  "mix_info": { "mix_id": "999", "mix_name": "午夜怪谈", "statis": { "current_episode": 3, "updated_to_episode": 3 } }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(page2))

        val mix = parser.parseMix("999")
        assertNotNull(mix)
        assertEquals("999", mix.mixId)
        assertEquals("午夜怪谈", mix.name)
        assertEquals("深夜说书", mix.author)
        assertEquals(3, mix.episodes.size)
        assertEquals(listOf("ep_1", "ep_2", "ep_3"), mix.episodes.map { it.awemeId })
        assertEquals(listOf(1, 2, 3), mix.episodes.map { it.mixInfo?.currentEpisode })
        assertEquals("https://cdn.example.com/play/1.mp4", mix.episodes[0].videoUrl)
    }

    @Test
    fun `auth token detector recognizes douyin session cookies`() {
        org.junit.Assert.assertTrue(DouyinAuthValidator.hasAuthToken("ttwid=abc; sessionid=xyz123; path=/"))
        org.junit.Assert.assertTrue(DouyinAuthValidator.hasAuthToken("sid_tt=token999"))
        org.junit.Assert.assertFalse(DouyinAuthValidator.hasAuthToken("ttwid=guest_only_token"))
    }

    @Test
    fun `single video parse never attaches login cookie`() = runTest {
        val authedParser = SharePageDouyinParser(
            httpClient = OkHttpClient(),
            shareBaseUrl = server.url("/").toString(),
            pageDelayRangeMs = 0L..0L,
            authCookieProvider = { "sessionid=secret_user_cookie" },
        )
        val fullHtml = """
            <html><script>
            window._ROUTER_DATA = {
              "loaderData": {
                "video_(id)/page": {
                  "videoInfoRes": {
                    "item_list": [{
                      "aweme_id": "12345",
                      "desc": "单视频测试",
                      "author": { "nickname": "作者" },
                      "video": { "duration": 10000, "play_addr": { "url_list": ["https://cdn.example.com/play/1.mp4"] } }
                    }]
                  }
                }
              }
            };
            </script></html>
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(fullHtml))

        authedParser.parseVideo("12345")
        val recorded = server.takeRequest()
        org.junit.Assert.assertFalse(recorded.getHeader("Cookie").orEmpty().contains("secret_user_cookie"))
    }

    @Test
    fun `parses douyin creator profile and paginated user posts`() = runTest {
        val secUid = "MS4wLjABAAAA_creator_test"
        // 1) Warm-up share/user page
        server.enqueue(MockResponse().setResponseCode(200).setBody("<html>ok</html>"))
        // 2) user/info profile
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "status_code": 0,
                  "user_info": {
                    "sec_uid": "$secUid",
                    "nickname": "深夜说书人",
                    "aweme_count": 2,
                    "avatar_larger": { "url_list": ["https://cdn.example.com/avatar.jpg"] }
                  }
                }
                """.trimIndent(),
            ),
        )
        // 3) aweme/post page 1
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "status_code": 0,
                  "has_more": 0,
                  "max_cursor": 0,
                  "aweme_list": [
                    {
                      "aweme_id": "90001",
                      "desc": "聊斋夜话 第一回",
                      "create_time": 1710000100,
                      "author": { "nickname": "深夜说书人" },
                      "video": { "duration": 600000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/1.mp4"] } }
                    },
                    {
                      "aweme_id": "90002",
                      "desc": "聊斋夜话 第二回",
                      "create_time": 1710000200,
                      "author": { "nickname": "深夜说书人" },
                      "video": { "duration": 420000, "play_addr": { "url_list": ["https://cdn.example.com/playwm/2.mp4"] } }
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val result = parser.parseInputResult("https://www.douyin.com/user/$secUid")
        assertTrue(result is ParseResult.Mix)
        val mix = (result as ParseResult.Mix).mix
        assertEquals("dy_user_$secUid", mix.mixId)
        assertEquals("深夜说书人的作品", mix.name)
        assertEquals("深夜说书人", mix.author)
        assertEquals("https://cdn.example.com/avatar.jpg", mix.coverUrl)
        assertEquals(2, mix.episodes.size)
        assertEquals(listOf("90001", "90002"), mix.episodes.map { it.awemeId })
    }
}
