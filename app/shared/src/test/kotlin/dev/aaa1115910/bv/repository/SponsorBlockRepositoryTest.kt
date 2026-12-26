package dev.aaa1115910.bv.repository

import dev.aaa1115910.bv.player.entity.SponsorBlockCategory
import kotlin.test.Test
import kotlin.test.assertEquals

class SponsorBlockRepositoryTest {
    @Test
    fun computesSha256Prefix4() {
        assertEquals("7520", SponsorBlockRepository.sha256Prefix4("BV1bY4y1v7Mb"))
    }

    @Test
    fun filtersSegmentsByBvidCidActionTypeAndDuration() {
        val raw = """
            [
              {
                "videoID": "BV1other00000",
                "segments": [
                  {"UUID": "other-1", "category": "sponsor", "actionType": "skip", "segment": [10.0, 20.0]}
                ]
              },
              {
                "videoID": "BV1bY4y1v7Mb",
                "segments": [
                  {"UUID": "s-outro", "category": "outro", "actionType": "skip", "cid": "564881041", "segment": [120.5, 135.0]},
                  {"UUID": "s-sponsor", "category": "sponsor", "actionType": "skip", "cid": "564881041", "segment": [18.913, 32.876]},
                  {"UUID": "s-wrong-cid", "category": "intro", "actionType": "skip", "cid": "999999999", "segment": [0.0, 10.0]},
                  {"UUID": "s-any-cid", "category": "interaction", "actionType": "skip", "cid": "", "segment": [60.0, 65.0]},
                  {"UUID": "s-mute", "category": "sponsor", "actionType": "mute", "cid": "564881041", "segment": [40.0, 50.0]},
                  {"UUID": "s-too-short", "category": "intro", "actionType": "skip", "cid": "564881041", "segment": [1.0, 1.2]},
                  {"UUID": "s-unknown", "category": "poi_highlight", "actionType": "poi", "cid": "564881041", "segment": [5.0, 5.0]}
                ]
              }
            ]
        """.trimIndent()

        val parsed = SponsorBlockRepository.parseHashedResponse(raw)
        val segments = SponsorBlockRepository.filterSegmentsForVideo(parsed, "BV1bY4y1v7Mb", 564881041L)

        assertEquals(3, segments.size)
        assertEquals("s-sponsor", segments[0].uuid)
        assertEquals(SponsorBlockCategory.Sponsor, segments[0].category)
        assertEquals(18_913L, segments[0].startMs)
        assertEquals(32_876L, segments[0].endMs)

        assertEquals("s-any-cid", segments[1].uuid)
        assertEquals(SponsorBlockCategory.Interaction, segments[1].category)

        assertEquals("s-outro", segments[2].uuid)
        assertEquals(SponsorBlockCategory.Outro, segments[2].category)
    }
}
