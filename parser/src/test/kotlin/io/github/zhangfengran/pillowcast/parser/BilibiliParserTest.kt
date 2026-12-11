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
import io.github.zhangfengran.pillowcast.core.model.ParsedMix
import io.github.zhangfengran.pillowcast.core.model.ParsedVideo
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BilibiliParserTest {

    private lateinit var server: MockWebServer
    private lateinit var parser: BilibiliParser

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        parser = BilibiliParser(
            httpClient = OkHttpClient(),
            apiBaseUrl = server.url("/").toString(),
            pageDelayRangeMs = 0L..0L,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `extracts and classifies bilibili share texts short links collections and bare BV`() {
        val shareShort = BilibiliLinkExtractor.extract("【【助眠】雨夜故事合集-哔哩哔哩】 https://b23.tv/AbCdEfG!")
        assertEquals(BilibiliLink.Short("https://b23.tv/AbCdEfG"), shareShort)

        val videoWithPage = BilibiliLinkExtractor.extract("来看看 https://www.bilibili.com/video/BV1xx411c7mD/?p=3&vd_source=abc")
        assertEquals(
            BilibiliLink.Video(
                rawUrl = "https://www.bilibili.com/video/BV1xx411c7mD/?p=3&vd_source=abc",
                bvid = "BV1xx411c7mD",
                aid = null,
                page = 3,
            ),
            videoWithPage,
        )

        val avVideo = BilibiliLinkExtractor.extract("https://m.bilibili.com/video/av170001?p=2")
        assertEquals(
            BilibiliLink.Video(
                rawUrl = "https://m.bilibili.com/video/av170001?p=2",
                bvid = null,
                aid = 170001L,
                page = 2,
            ),
            avVideo,
        )

        val bareBv = BilibiliLinkExtractor.extract("睡前推荐 BV1xx411c7mD 很有意思")
        assertEquals("BV1xx411c7mD", (bareBv as BilibiliLink.Video).bvid)

        val seasonOld = BilibiliLinkExtractor.extract("https://space.bilibili.com/123456/channel/collectiondetail?sid=889900")
        assertEquals(BilibiliLink.Season("https://space.bilibili.com/123456/channel/collectiondetail?sid=889900", 123456L, 889900L), seasonOld)

        val seasonNew = BilibiliLinkExtractor.extract("https://space.bilibili.com/123456/lists/889900?type=season")
        assertEquals(BilibiliLink.Season("https://space.bilibili.com/123456/lists/889900?type=season", 123456L, 889900L), seasonNew)

        val seasonListPlayer = BilibiliLinkExtractor.extract("https://www.bilibili.com/list/123456?sid=889900")
        assertEquals(BilibiliLink.Season("https://www.bilibili.com/list/123456?sid=889900", 123456L, 889900L), seasonListPlayer)

        val seriesLink = BilibiliLinkExtractor.extract("https://space.bilibili.com/123456/lists/7766?type=series")
        assertEquals(BilibiliLink.Series("https://space.bilibili.com/123456/lists/7766?type=series", 123456L, 7766L), seriesLink)

        val bangumi = BilibiliLinkExtractor.extract("https://www.bilibili.com/bangumi/play/ep12345")
        assertTrue(bangumi is BilibiliLink.Unsupported)
    }

    @Test
    fun `wbi signer matches official bilibili-API-collect test vector`() {
        val imgKey = BilibiliWbiSigner.extractKeyFromUrl("https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png")!!
        val subKey = BilibiliWbiSigner.extractKeyFromUrl("https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png")!!
        val mixinKey = BilibiliWbiSigner.computeMixinKey(imgKey, subKey)
        assertEquals("ea1db124af3c7062474693fa704f4ff8", mixinKey)

        val signed = BilibiliWbiSigner.signQuery(
            params = mapOf("foo" to "114", "bar" to "514", "zab" to "1919810"),
            mixinKey = mixinKey,
            wtsSeconds = 1702204169L,
        )
        assertEquals("bar=514&foo=114&wts=1702204169&zab=1919810&w_rid=8f6f2b5b3d485fe1886cec6a0be8c5d4", signed)
    }

    @Test
    fun `bilibili IDs are filename and cache URI safe and round-trip cleanly`() {
        val safePattern = Regex("""^[A-Za-z0-9_]+$""")
        val trackId = BilibiliIds.buildTrackId("BV1xx411c7mD", 170001L, page = 3)
        assertEquals("bili_BV1xx411c7mD_p3", trackId)
        assertTrue(safePattern.matches(trackId))
        assertEquals(BilibiliIds.TrackKey("BV1xx411c7mD", null, 3), BilibiliIds.parseTrackId(trackId))
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=3", PlatformLinkDetector.buildCanonicalVideoUrl(trackId))

        val seasonMixId = BilibiliIds.buildSeasonMixId(12345L, 67890L)
        assertTrue(safePattern.matches(seasonMixId))
        assertEquals(BilibiliIds.MixKey.Season(12345L, 67890L), BilibiliIds.parseMixId(seasonMixId))
        assertEquals("https://space.bilibili.com/12345/lists/67890?type=season", PlatformLinkDetector.buildCanonicalCollectionUrl(seasonMixId))
    }

    @Test
    fun `parses single video DASH 192k audio prefers official upos CDN and extracts embedded ugc_season`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/x/frontend/finger/spi") -> MockResponse().setBody(
                        """{"code":0,"data":{"b_3":"TEST-BUVID3-INFOC","b_4":"TEST-BUVID4"}}""",
                    )
                    path.startsWith("/x/web-interface/nav") -> MockResponse().setBody(
                        """
                        {
                          "code": -101,
                          "data": {
                            "isLogin": false,
                            "wbi_img": {
                              "img_url": "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png",
                              "sub_url": "https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/x/web-interface/view") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "bvid": "BV1xx411c7mD",
                            "aid": 170001,
                            "cid": 990001,
                            "title": "睡前通鉴 第2讲",
                            "pic": "http://i0.hdslb.com/bfs/archive/cover.jpg",
                            "pubdate": 1710000200,
                            "duration": 1800,
                            "owner": { "mid": 556677, "name": "历史助眠君", "face": "http://i1.hdslb.com/face.jpg" },
                            "pages": [
                              { "cid": 990001, "page": 1, "part": "睡前通鉴 第2讲", "duration": 1800 }
                            ],
                            "ugc_season": {
                              "id": 334455,
                              "title": "资治通鉴睡前讲",
                              "cover": "http://i0.hdslb.com/bfs/archive/season.jpg",
                              "mid": 556677,
                              "ep_count": 2,
                              "sections": [
                                {
                                  "episodes": [
                                    {
                                      "aid": 170000,
                                      "bvid": "BV1aa411c7mA",
                                      "cid": 990000,
                                      "title": "睡前通鉴 第1讲",
                                      "arc": { "pic": "http://i0.hdslb.com/ep1.jpg", "duration": 1500, "pubdate": 1710000100 }
                                    },
                                    {
                                      "aid": 170001,
                                      "bvid": "BV1xx411c7mD",
                                      "cid": 990001,
                                      "title": "睡前通鉴 第2讲",
                                      "arc": { "pic": "http://i0.hdslb.com/ep2.jpg", "duration": 1800, "pubdate": 1710000200 }
                                    }
                                  ]
                                }
                              ]
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/x/player/wbi/playurl") -> {
                        assertTrue("Expected WBI signature in query: $path", path.contains("w_rid=") && path.contains("wts="))
                        assertTrue("Expected guest buvid3 cookie", request.getHeader("Cookie").orEmpty().contains("buvid3=TEST-BUVID3-INFOC"))
                        MockResponse().setBody(
                            """
                            {
                              "code": 0,
                              "data": {
                                "dash": {
                                  "audio": [
                                    {
                                      "id": 30216,
                                      "bandwidth": 64000,
                                      "codecs": "mp4a.40.2",
                                      "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/low_64k.m4s"
                                    },
                                    {
                                      "id": 30280,
                                      "bandwidth": 192000,
                                      "codecs": "mp4a.40.2",
                                      "baseUrl": "https://xy123.mcdn.bilivideo.cn:4483/flaky_pcdn_192k.m4s",
                                      "backupUrl": [
                                        "https://upos-sz-mirrorhw.bilivideo.com/official_192k.m4s"
                                      ]
                                    }
                                  ]
                                }
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val video = parser.parseInput("【历史助眠】 https://www.bilibili.com/video/BV1xx411c7mD")
        assertEquals("bili_BV1xx411c7mD_p1", video.awemeId)
        assertEquals("睡前通鉴 第2讲", video.title)
        assertEquals("历史助眠君", video.author)
        assertEquals("https://i0.hdslb.com/bfs/archive/cover.jpg", video.coverUrl)
        assertEquals(1_800_000L, video.durationMs)
        assertEquals("https://upos-sz-mirrorhw.bilivideo.com/official_192k.m4s", video.audioOnlyUrl)
        assertEquals("https://www.bilibili.com/", video.requestHeaders["Referer"])
        assertFalse(video.isBackgroundMusicOnly)

        val mixSummary = video.mixInfo
        assertNotNull(mixSummary)
        assertEquals("bili_season_556677_334455", mixSummary?.mixId)
        assertEquals("资治通鉴睡前讲", mixSummary?.name)
        assertEquals(2, mixSummary?.currentEpisode)
        assertEquals(2, mixSummary?.totalEpisodes)

        // Parsing the discovered season immediately hits the warm ugc_season cache
        val fullMix = parser.parseMix(mixSummary!!.mixId)
        assertEquals("资治通鉴睡前讲", fullMix.name)
        assertEquals(2, fullMix.episodes.size)
        assertEquals("bili_BV1aa411c7mA_p1", fullMix.episodes[0].awemeId)
        assertEquals("bili_BV1xx411c7mD_p1", fullMix.episodes[1].awemeId)
    }

    @Test
    fun `parses multi-part video requested page and exposes all parts as collection`() = runTest {
        val playUrlCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/x/frontend/finger/spi") -> MockResponse().setBody("""{"code":0,"data":{"b_3":"B3"}}""")
                    path.startsWith("/x/web-interface/nav") -> MockResponse().setBody(
                        """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    )
                    path.startsWith("/x/web-interface/view") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "bvid": "BV1mp411c7mZ",
                            "aid": 20001,
                            "cid": 301,
                            "title": "三体有声书全集",
                            "pic": "https://i0.hdslb.com/santi.jpg",
                            "duration": 3600,
                            "owner": { "mid": 999, "name": "夜读电台" },
                            "pages": [
                              { "cid": 301, "page": 1, "part": "第一章 科学边界", "duration": 1200 },
                              { "cid": 302, "page": 2, "part": "第二章 台球", "duration": 1400 },
                              { "cid": 303, "page": 3, "part": "第三章 射手与农场主", "duration": 1000 }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/x/player/wbi/playurl") -> {
                        val callNum = playUrlCalls.incrementAndGet()
                        // Simulate WBI expired (-352) on first attempt to verify automatic key refresh & retry
                        if (callNum == 1) {
                            MockResponse().setBody("""{"code":-352,"message":"风控校验失败"}""")
                        } else {
                            assertTrue(path.contains("cid=302"))
                            MockResponse().setBody(
                                """{"code":0,"data":{"dash":{"audio":[{"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","base_url":"https://upos-sz.bilivideo.com/p2.m4s"}]}}}""",
                            )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val p2 = parser.parseInput("https://www.bilibili.com/video/BV1mp411c7mZ?p=2")
        assertEquals("bili_BV1mp411c7mZ_p2", p2.awemeId)
        assertEquals("三体有声书全集 - P2 第二章 台球", p2.title)
        assertEquals(1_400_000L, p2.durationMs)
        assertEquals("https://upos-sz.bilivideo.com/p2.m4s", p2.audioOnlyUrl)
        assertEquals("bili_parts_BV1mp411c7mZ", p2.mixInfo?.mixId)
        assertEquals(2, p2.mixInfo?.currentEpisode)
        assertEquals(3, p2.mixInfo?.totalEpisodes)
        assertEquals(2, playUrlCalls.get())

        val partsMix = parser.parseMix("bili_parts_BV1mp411c7mZ")
        assertEquals("三体有声书全集", partsMix.name)
        assertEquals(3, partsMix.episodes.size)
        assertEquals(listOf("第一章 科学边界", "第二章 台球", "第三章 射手与农场主"), partsMix.episodes.map { it.title })
        assertEquals(listOf("bili_BV1mp411c7mZ_p1", "bili_BV1mp411c7mZ_p2", "bili_BV1mp411c7mZ_p3"), partsMix.episodes.map { it.awemeId })
    }

    @Test
    fun `platform routing parser dispatches douyin and bilibili inputs and IDs accurately`() = runTest {
        val fakeDouyin = object : DouyinParser {
            override val name = "FakeDouyin"
            override suspend fun parseInput(rawInput: String) =
                ParsedVideo(awemeId = "7300001", title = "抖音作品", author = "抖音作者", videoUrl = "https://douyin.example/1.mp4")
            override suspend fun parseVideo(awemeId: String, isNote: Boolean) =
                ParsedVideo(awemeId = awemeId, title = "抖音-$awemeId", author = "抖音作者", videoUrl = "https://douyin.example/$awemeId.mp4")
            override suspend fun parseMix(mixId: String, onProgress: (Int, Int?) -> Unit) =
                ParsedMix(mixId = mixId, name = "抖音合集", author = "抖音作者")
        }
        val fakeBilibili = object : DouyinParser {
            override val name = "FakeBilibili"
            override suspend fun parseInput(rawInput: String) =
                ParsedVideo(awemeId = "bili_BV1xx411c7mD_p1", title = "B站作品", author = "UP主", audioOnlyUrl = "https://bili.example/1.m4s")
            override suspend fun parseVideo(awemeId: String, isNote: Boolean) =
                ParsedVideo(awemeId = awemeId, title = "B站-$awemeId", author = "UP主", audioOnlyUrl = "https://bili.example/$awemeId.m4s")
            override suspend fun parseMix(mixId: String, onProgress: (Int, Int?) -> Unit) =
                ParsedMix(mixId = mixId, name = "B站合集", author = "UP主")
        }

        val router = PlatformRoutingParser(douyinParser = fakeDouyin, bilibiliParser = fakeBilibili)

        val dyRes = router.parseInputResult("7.43 复制打开抖音 https://v.douyin.com/iAbCdEf/")
        assertEquals("7300001", (dyRes as ParseResult.SingleVideo).video.awemeId)

        val biliRes = router.parseInputResult("【睡前故事-哔哩哔哩】 https://b23.tv/XyZ123")
        assertEquals("bili_BV1xx411c7mD_p1", (biliRes as ParseResult.SingleVideo).video.awemeId)

        assertEquals("抖音-7300001", router.parseVideo("7300001").title)
        assertEquals("B站-bili_BV1xx411c7mD_p2", router.parseVideo("bili_BV1xx411c7mD_p2").title)

        assertEquals("抖音合集", router.parseMix("799999").name)
        assertEquals("B站合集", router.parseMix("bili_season_123_456").name)
    }

    @Test
    fun `paginates direct space season collection link and enriches author`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/x/frontend/finger/spi") -> MockResponse().setBody("""{"code":0,"data":{"b_3":"B3"}}""")
                    path.startsWith("/x/web-interface/nav") -> MockResponse().setBody(
                        """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    )
                    path.startsWith("/x/polymer/web-space/seasons_archives_list") && path.contains("page_num=1") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "meta": { "season_id": 7788, "name": "深夜怪谈录", "cover": "http://i0.hdslb.com/season7788.jpg", "total": 2 },
                            "page": { "page_num": 1, "page_size": 1, "total": 2 },
                            "archives": [
                              { "aid": 101, "bvid": "BV1s1411c7mA", "title": "怪谈 01", "pic": "http://i0.hdslb.com/1.jpg", "duration": 600, "pubdate": 1700000100 }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/x/polymer/web-space/seasons_archives_list") && path.contains("page_num=2") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "meta": { "season_id": 7788, "name": "深夜怪谈录", "cover": "http://i0.hdslb.com/season7788.jpg", "total": 2 },
                            "page": { "page_num": 2, "page_size": 1, "total": 2 },
                            "archives": [
                              { "aid": 102, "bvid": "BV1s2411c7mB", "title": "怪谈 02", "pic": "http://i0.hdslb.com/2.jpg", "duration": 720, "pubdate": 1700000200 }
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                    path.startsWith("/x/web-interface/view") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "bvid": "BV1s1411c7mA",
                            "aid": 101,
                            "cid": 501,
                            "title": "怪谈 01",
                            "owner": { "mid": 888, "name": "怪谈电台UP" },
                            "pages": [{ "cid": 501, "page": 1, "part": "怪谈 01", "duration": 600 }]
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val res = parser.parseInputResult("https://space.bilibili.com/888/lists/7788?type=season")
        assertTrue(res is ParseResult.Mix)
        val mix = (res as ParseResult.Mix).mix
        assertEquals("bili_season_888_7788", mix.mixId)
        assertEquals("深夜怪谈录", mix.name)
        assertEquals("怪谈电台UP", mix.author)
        assertEquals("https://i0.hdslb.com/season7788.jpg", mix.coverUrl)
        assertEquals(2, mix.episodes.size)
        assertEquals(listOf("bili_BV1s1411c7mA_p1", "bili_BV1s2411c7mB_p1"), mix.episodes.map { it.awemeId })
    }

    @Test
    fun `extracts video metadata and DASH audio directly from SSR HTML in a single request`() = runTest {
        val apiCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.startsWith("/video/BV1ss411c7mS")) {
                    MockResponse()
                        .addHeader("Set-Cookie", "buvid3=SSR_BUVID3_INFOC; Path=/")
                        .setBody(
                            """
                            <!DOCTYPE html><html><head><script>
                            window.__INITIAL_STATE__={
                              "bvid":"BV1ss411c7mS",
                              "p":1,
                              "videoData":{
                                "bvid":"BV1ss411c7mS",
                                "aid":88001,
                                "cid":77001,
                                "title":"雨夜白噪音 SSR 直提测试",
                                "pic":"http://i0.hdslb.com/ssr_cover.jpg",
                                "pubdate":1720000000,
                                "duration":900,
                                "owner":{"mid":321,"name":"枕边雨声UP"},
                                "pages":[{"cid":77001,"page":1,"part":"雨夜白噪音","duration":900}]
                              }
                            };
                            window.__playinfo__={
                              "code":0,
                              "data":{
                                "dash":{
                                  "audio":[
                                    {"id":30280,"bandwidth":192000,"codecs":"mp4a.40.2","baseUrl":"https://upos-sz-mirrorcos.bilivideo.com/ssr_192k.m4s"}
                                  ]
                                }
                              }
                            };
                            </script></head><body></body></html>
                            """.trimIndent(),
                        )
                } else {
                    if (path.startsWith("/x/web-interface/") || path.startsWith("/x/player/")) {
                        apiCalls.incrementAndGet()
                    }
                    MockResponse().setResponseCode(412)
                }
            }
        }

        val ssrParser = BilibiliParser(
            httpClient = OkHttpClient(),
            apiBaseUrl = server.url("/").toString(),
            webBaseUrl = server.url("/").toString(),
            pageDelayRangeMs = 0L..0L,
        )

        val parsed = ssrParser.parseInput("https://www.bilibili.com/video/BV1ss411c7mS")
        assertEquals("bili_BV1ss411c7mS_p1", parsed.awemeId)
        assertEquals("雨夜白噪音 SSR 直提测试", parsed.title)
        assertEquals("枕边雨声UP", parsed.author)
        assertEquals("https://i0.hdslb.com/ssr_cover.jpg", parsed.coverUrl)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/ssr_192k.m4s", parsed.audioOnlyUrl)
        // Zero api.bilibili.com calls were needed!
        assertEquals(0, apiCalls.get())
    }

    @Test
    fun `recovers from initial HTTP 412 by refreshing bili_ticket session and falls back to WebView if still blocked`() = runTest {
        // 1. Verify BilibiliTicketSigner HMAC-SHA256 & _uuid format
        val infocId = BilibiliTicketSigner.generateClientInfocId(1700012345L)
        assertTrue("Expected 5-digit ms + infoc suffix: $infocId", infocId.endsWith("12345infoc") && infocId.length == 46)
        val hexSign = BilibiliTicketSigner.computeTicketHexSign(1710000000L)
        assertEquals(64, hexSign.length)

        // 2. Simulate HTTP 412 on first seasons_archives_list call, succeeding after session + bili_ticket refresh
        val seasonCalls = AtomicInteger(0)
        val ticketCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/x/frontend/finger/spi") -> MockResponse().setBody("""{"code":0,"data":{"b_3":"REAL_B3_INFOC","b_4":"REAL_B4"}}""")
                    path.startsWith("/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket") -> {
                        ticketCalls.incrementAndGet()
                        MockResponse().setBody(
                            """{"code":0,"data":{"ticket":"jwt_bili_ticket_xyz","nav":{"img":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                        )
                    }
                    path.startsWith("/x/web-interface/nav") -> MockResponse().setBody(
                        """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    )
                    path.startsWith("/x/polymer/web-space/seasons_archives_list") -> {
                        assertTrue("Expected dm_img_str fingerprint param in $path", path.contains("dm_img_str="))
                        val cookieHeader = request.getHeader("Cookie").orEmpty()
                        assertTrue("Expected bili_ticket & _uuid in cookies: $cookieHeader", cookieHeader.contains("bili_ticket=jwt_bili_ticket_xyz") && cookieHeader.contains("_uuid="))
                        if (seasonCalls.incrementAndGet() == 1) {
                            MockResponse().setResponseCode(412).setBody("Precondition Failed")
                        } else {
                            MockResponse().setBody(
                                """
                                {
                                  "code": 0,
                                  "data": {
                                    "meta": { "season_id": 9001, "name": "恢复测试合集", "total": 1 },
                                    "page": { "page_num": 1, "page_size": 30, "total": 1 },
                                    "archives": [
                                      { "aid": 501, "bvid": "BV1rc411c7mR", "title": "第1集", "duration": 300 }
                                    ]
                                  }
                                }
                                """.trimIndent(),
                            )
                        }
                    }
                    path.startsWith("/x/web-interface/view") -> MockResponse().setBody(
                        """{"code":0,"data":{"bvid":"BV1rc411c7mR","aid":501,"cid":601,"title":"第1集","owner":{"mid":77,"name":"测试UP"},"pages":[{"cid":601,"page":1,"part":"第1集","duration":300}]}}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val mix = parser.parseMix("bili_season_77_9001")
        assertEquals("恢复测试合集", mix.name)
        assertEquals(2, seasonCalls.get())
        assertTrue(ticketCalls.get() >= 2)

        // 3. Verify CompositeBilibiliParser delegates to WebView fallback when HTTP 412 persists
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(412)
        }
        val fallbackWebView = object : DouyinParser {
            override val name = "FakeBiliWebView"
            override suspend fun parseInput(rawInput: String) = parseVideo("bili_BV1wv411c7mW_p1")
            override suspend fun parseVideo(awemeId: String, isNote: Boolean) = ParsedVideo(
                awemeId = awemeId,
                title = "WebView兜底成功",
                author = "UP主",
                audioOnlyUrl = "https://upos-sz.bilivideo.com/wv_ok.m4s",
            )
        }
        val composite = CompositeBilibiliParser(primaryParser = parser, webViewFallbackParser = fallbackWebView)
        val rescued = composite.parseInput("https://www.bilibili.com/video/BV1wv411c7mW")
        assertEquals("WebView兜底成功", rescued.title)
        assertEquals("https://upos-sz.bilivideo.com/wv_ok.m4s", rescued.audioOnlyUrl)
    }

    @Test
    fun `prefers collection over bvid in playlist player urls and parses seasons_series_list`() {
        val listWithBvid = BilibiliLinkExtractor.extract(
            "https://www.bilibili.com/list/179444595?sid=7703439&bvid=BV1U1Cvz6Ei4",
        )
        assertTrue(listWithBvid is BilibiliLink.Season)
        val seasonLink = listWithBvid as BilibiliLink.Season
        assertEquals(179444595L, seasonLink.mid)
        assertEquals(7703439L, seasonLink.seasonId)

        val overviewJson = """
            {
              "code": 0,
              "data": {
                "items_lists": {
                  "seasons_list": [],
                  "series_list": [
                    {
                      "meta": {
                        "series_id": 88421,
                        "mid": 179444595,
                        "name": "睡前历史系列",
                        "total": 12
                      },
                      "archives": [
                        { "aid": 998877, "bvid": "BV1sr411c7mS" }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val previews = BilibiliJsonParser.parseSeasonsSeriesOverview(overviewJson, fallbackMid = 179444595L)
        assertEquals(1, previews.size)
        assertEquals("bili_series_179444595_88421", previews[0].mixId)
        assertTrue(previews[0].isSeries)
        assertEquals("睡前历史系列", previews[0].name)
        assertTrue("BV1sr411c7mS" in previews[0].previewBvids)
    }

    @Test
    fun `extracts and parses bilibili uploader homepage works list`() = runTest {
        val spaceLink = BilibiliLinkExtractor.extract("https://space.bilibili.com/179444595/video")
        assertTrue(spaceLink is BilibiliLink.Uploader)
        assertEquals(179444595L, (spaceLink as BilibiliLink.Uploader).mid)

        val mobileSpaceLink = BilibiliLinkExtractor.extract("https://m.bilibili.com/space/179444595")
        assertTrue(mobileSpaceLink is BilibiliLink.Uploader)
        assertEquals(179444595L, (mobileSpaceLink as BilibiliLink.Uploader).mid)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/x/frontend/finger/spi") -> MockResponse().setBody(
                        """{"code":0,"data":{"b_3":"UP-BUVID3","b_4":"UP-BUVID4"}}""",
                    )
                    path.startsWith("/x/web-interface/nav") -> MockResponse().setBody(
                        """{"code":0,"data":{"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    )
                    path.startsWith("/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket") -> MockResponse().setBody(
                        """{"code":0,"data":{"ticket":"mock_ticket_value"}}""",
                    )
                    path.startsWith("/x/web-interface/card") -> MockResponse().setBody(
                        """{"code":0,"data":{"archive_count":2,"card":{"mid":"179444595","name":"助眠故事UP","face":"http://i0.hdslb.com/up_avatar.jpg"}}}""",
                    )
                    path.startsWith("/x/space/wbi/arc/search") -> MockResponse().setBody(
                        """
                        {
                          "code": 0,
                          "data": {
                            "page": { "pn": 1, "ps": 30, "count": 2 },
                            "list": {
                              "vlist": [
                                { "bvid": "BV1u1411c7mA", "aid": 201, "title": "夜话第一期", "author": "助眠故事UP", "pic": "http://i0.hdslb.com/v1.jpg", "length": "12:30", "created": 1710000100 },
                                { "bvid": "BV1u2411c7mB", "aid": 202, "title": "夜话第二期", "author": "助眠故事UP", "pic": "http://i0.hdslb.com/v2.jpg", "length": "1:05:10", "created": 1710000200 }
                              ]
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val res = parser.parseInputResult("https://space.bilibili.com/179444595")
        assertTrue(res is ParseResult.Mix)
        val mix = (res as ParseResult.Mix).mix
        assertEquals("bili_up_179444595", mix.mixId)
        assertEquals("助眠故事UP的投稿", mix.name)
        assertEquals("助眠故事UP", mix.author)
        assertEquals("https://i0.hdslb.com/up_avatar.jpg", mix.coverUrl)
        assertEquals(2, mix.episodes.size)
        assertEquals(750_000L, mix.episodes[0].durationMs)
        assertEquals(3_910_000L, mix.episodes[1].durationMs)
    }
}
