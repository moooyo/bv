package dev.aaa1115910.bv.player.entity

import androidx.compose.runtime.Immutable

enum class SponsorBlockCategory(
    val apiName: String,
    val displayName: String,
    val skipTipLabel: String,
    val colorArgb: Long,
) {
    Sponsor("sponsor", "恰饭广告", "恰饭广告", 0xFF00D400L),
    SelfPromo("selfpromo", "自我推广", "自我推广", 0xFFFFFF00L),
    Intro("intro", "片头/过场", "片头", 0xFF00FFFFL),
    Outro("outro", "片尾/鸣谢", "片尾", 0xFF2B6CFFL),
    Interaction("interaction", "三连提醒", "三连提醒", 0xFFCC00FFL),
    Preview("preview", "预告/回顾", "预告片段", 0xFF008FD6L),
    Filler("filler", "水时长/闲聊", "闲聊片段", 0xFF9B59FFL),
    MusicOfftopic("music_offtopic", "非音乐部分", "非音乐部分", 0xFFFF9900L),
    PoiHighlight("poi_highlight", "高能时刻", "高能时刻", 0xFFFF1684L);

    val isPoi: Boolean
        get() = this == PoiHighlight

    companion object {
        fun fromApiName(name: String): SponsorBlockCategory? =
            entries.firstOrNull { it.apiName.equals(name, ignoreCase = true) }
    }
}

@Immutable
data class SponsorBlockSegment(
    val uuid: String,
    val category: SponsorBlockCategory,
    val actionType: String,
    val startMs: Long,
    val endMs: Long,
    val cid: Long? = null,
) {
    val durationSec: Int
        get() = ((endMs - startMs).coerceAtLeast(0L) / 1000L).toInt()
}
