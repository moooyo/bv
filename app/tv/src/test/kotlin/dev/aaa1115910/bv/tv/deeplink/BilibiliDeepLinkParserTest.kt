package dev.aaa1115910.bv.tv.deeplink

import dev.aaa1115910.biliapi.util.AvBvConverter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BilibiliDeepLinkParserTest {
    @Test
    fun parsesBvidAndAvidWebUrls() {
        val sampleAid = 170001L
        val sampleBv = AvBvConverter.av2bv(sampleAid)

        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid, partIndex = 2),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/video/$sampleBv/?p=2&vd_source=abc")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid, partIndex = 3, startTimeSec = 95),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/video/$sampleBv/?p=3&t=95.5")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid, startTimeSec = 3723),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/video/$sampleBv?t=1h2m3s")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid, startTimeSec = 123),
            BilibiliDeepLinkParser.parse("https://m.bilibili.com/video/$sampleBv?start_progress=123456")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid, startTimeSec = 42),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/video/$sampleBv#t=42")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("https://m.bilibili.com/video/$sampleBv")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/s/video/$sampleBv")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("https://bilibili.com/video/av$sampleAid")
        )
    }

    @Test
    fun parsesBangumiEpisodeAndSeasonUrls() {
        assertEquals(
            BilibiliDeepLinkTarget.Season(epId = 789012),
            BilibiliDeepLinkParser.parse("https://www.bilibili.com/bangumi/play/ep789012?from_spmid=123")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Season(seasonId = 45678),
            BilibiliDeepLinkParser.parse("https://m.bilibili.com/bangumi/play/ss45678")
        )
    }

    @Test
    fun parsesB23DirectTokensAndShortLinks() {
        val sampleAid = 170001L
        val sampleBv = AvBvConverter.av2bv(sampleAid)

        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("https://b23.tv/$sampleBv")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Season(epId = 321),
            BilibiliDeepLinkParser.parse("https://b23.tv/ep321")
        )
        assertEquals(
            BilibiliDeepLinkTarget.ShortLink("https://b23.tv/AbCdEfG"),
            BilibiliDeepLinkParser.parse("https://b23.tv/AbCdEfG")
        )
    }

    @Test
    fun parsesLiveHandoffAndCustomScheme() {
        val sampleAid = 170001L
        val sampleBv = AvBvConverter.av2bv(sampleAid)

        assertEquals(
            BilibiliDeepLinkTarget.LiveRoom("https://live.bilibili.com/21452505"),
            BilibiliDeepLinkParser.parse("https://live.bilibili.com/21452505")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("bilibili://video/$sampleAid")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Video(sampleAid),
            BilibiliDeepLinkParser.parse("bilibili://video/$sampleBv")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Season(seasonId = 999),
            BilibiliDeepLinkParser.parse("bilibili://bangumi/season/999")
        )
        assertEquals(
            BilibiliDeepLinkTarget.Season(epId = 888),
            BilibiliDeepLinkParser.parse("bilibili://pgc/season/ep/888")
        )
    }

    @Test
    fun rejectsMalformedOrUnsupportedUrls() {
        assertNull(BilibiliDeepLinkParser.parse(""))
        assertNull(BilibiliDeepLinkParser.parse("https://www.bilibili.com/video/BV1short"))
        assertNull(BilibiliDeepLinkParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }
}
