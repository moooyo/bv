package dev.aaa1115910.bv.tv.deeplink

import dev.aaa1115910.biliapi.util.AvBvConverter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

sealed interface BilibiliDeepLinkTarget {
    data class Video(
        val aid: Long,
        val partIndex: Int? = null,
        val startTimeSec: Int? = null,
    ) : BilibiliDeepLinkTarget
    data class Season(val epId: Int? = null, val seasonId: Int? = null) : BilibiliDeepLinkTarget
    data class ShortLink(val url: String) : BilibiliDeepLinkTarget
    data class LiveRoom(val url: String) : BilibiliDeepLinkTarget
}

object BilibiliDeepLinkParser {
    private val BVID_REGEX = Regex("^BV1[1-9A-HJ-NP-Za-km-z]{9}$")
    private val AVID_REGEX = Regex("^[aA][vV](\\d+)$")
    private val EPID_REGEX = Regex("^[eE][pP](\\d+)$")
    private val SSID_REGEX = Regex("^[sS][sS](\\d+)$")
    private val DIGITS_REGEX = Regex("^\\d+$")
    private val HMS_TIME_REGEX = Regex("^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+(?:\\.\\d+)?)s?)?$", RegexOption.IGNORE_CASE)

    private val BILIBILI_WEB_HOSTS = setOf("bilibili.com", "www.bilibili.com", "m.bilibili.com")
    private val SHORT_LINK_HOSTS = setOf("b23.tv", "bili2233.cn")

    fun parse(rawUrl: String): BilibiliDeepLinkTarget? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotBlank() }
        val queryParams = parseQueryParams(uri.rawQuery, uri.rawFragment)

        return when (scheme) {
            "http", "https" -> parseWebUri(trimmed, host, segments, queryParams)
            "bilibili" -> parseCustomSchemeUri(host, segments, queryParams)
            else -> null
        }
    }

    private fun parseWebUri(
        rawUrl: String,
        host: String,
        segments: List<String>,
        queryParams: Map<String, String>,
    ): BilibiliDeepLinkTarget? {
        if (host == "live.bilibili.com") {
            return BilibiliDeepLinkTarget.LiveRoom(rawUrl)
        }

        if (host in SHORT_LINK_HOSTS) {
            val first = segments.firstOrNull() ?: return null
            parseToken(first, queryParams)?.let { return it }
            return BilibiliDeepLinkTarget.ShortLink(rawUrl)
        }

        if (host in BILIBILI_WEB_HOSTS) {
            val videoIdx = segments.indexOf("video")
            if (videoIdx >= 0 && videoIdx + 1 < segments.size) {
                return parseVideoId(segments[videoIdx + 1], queryParams)
            }
            val playIdx = segments.indexOf("play")
            if (playIdx >= 1 && segments[playIdx - 1] == "bangumi" && playIdx + 1 < segments.size) {
                return parseSeasonId(segments[playIdx + 1])
            }
        }

        return null
    }

    private fun parseCustomSchemeUri(
        host: String,
        segments: List<String>,
        queryParams: Map<String, String>,
    ): BilibiliDeepLinkTarget? {
        return when (host) {
            "video" -> segments.firstOrNull()?.let { token ->
                parseVideoId(token, queryParams) ?: token.takeIf { DIGITS_REGEX.matches(it) }?.toLongOrNull()
                    ?.takeIf { it > 0 }?.let { buildVideoTarget(it, queryParams) }
            }
            "bangumi", "pgc" -> {
                val first = segments.firstOrNull() ?: return null
                when (first.lowercase()) {
                    "season" -> {
                        val second = segments.getOrNull(1) ?: return null
                        if (second.equals("ep", ignoreCase = true)) {
                            segments.getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }
                                ?.let { BilibiliDeepLinkTarget.Season(epId = it) }
                        } else {
                            parseSeasonId(second) ?: second.toIntOrNull()?.takeIf { it > 0 }
                                ?.let { BilibiliDeepLinkTarget.Season(seasonId = it) }
                        }
                    }
                    "ep" -> segments.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
                        ?.let { BilibiliDeepLinkTarget.Season(epId = it) }
                    else -> parseSeasonId(first)
                }
            }
            else -> null
        }
    }

    private fun parseToken(token: String, queryParams: Map<String, String>): BilibiliDeepLinkTarget? {
        return parseVideoId(token, queryParams) ?: parseSeasonId(token)
    }

    private fun parseVideoId(token: String, queryParams: Map<String, String>): BilibiliDeepLinkTarget.Video? {
        if (BVID_REGEX.matches(token)) {
            val aid = runCatching { AvBvConverter.bv2av(token) }.getOrNull() ?: return null
            if (aid > 0L) return buildVideoTarget(aid, queryParams)
        }
        val avMatch = AVID_REGEX.matchEntire(token)
        if (avMatch != null) {
            val aid = avMatch.groupValues[1].toLongOrNull() ?: return null
            if (aid > 0L) return buildVideoTarget(aid, queryParams)
        }
        return null
    }

    private fun buildVideoTarget(aid: Long, queryParams: Map<String, String>): BilibiliDeepLinkTarget.Video {
        val partIndex = queryParams["p"]?.toIntOrNull()?.takeIf { it >= 1 }
        val startTimeSec = queryParams["t"]?.let(::parseTimeSeconds)
            ?: queryParams["start_progress"]?.toLongOrNull()?.takeIf { it >= 0L }?.let { (it / 1000L).toInt() }
        return BilibiliDeepLinkTarget.Video(
            aid = aid,
            partIndex = partIndex,
            startTimeSec = startTimeSec,
        )
    }

    private fun parseQueryParams(rawQuery: String?, rawFragment: String?): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        fun ingest(segment: String?) {
            if (segment.isNullOrBlank()) return
            for (pair in segment.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).trim().lowercase()
                val value = pair.substring(eq + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty() && key !in result) {
                    result[key] = value
                }
            }
        }
        ingest(rawQuery)
        ingest(rawFragment)
        return result
    }

    internal fun parseTimeSeconds(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        trimmed.toDoubleOrNull()?.let { sec ->
            if (sec.isFinite() && sec >= 0.0) return sec.toInt()
            return null
        }
        val match = HMS_TIME_REGEX.matchEntire(trimmed) ?: return null
        val h = match.groupValues[1].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
        val m = match.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
        val s = match.groupValues[3].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
        if (match.groupValues[1].isEmpty() && match.groupValues[2].isEmpty() && match.groupValues[3].isEmpty()) {
            return null
        }
        val total = h * 3600L + m * 60L + s.toLong()
        return total.takeIf { it >= 0L && it <= Int.MAX_VALUE }?.toInt()
    }

    private fun parseSeasonId(token: String): BilibiliDeepLinkTarget.Season? {
        EPID_REGEX.matchEntire(token)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
            return BilibiliDeepLinkTarget.Season(epId = it)
        }
        SSID_REGEX.matchEntire(token)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.let {
            return BilibiliDeepLinkTarget.Season(seasonId = it)
        }
        return null
    }

    /**
     * Resolves a b23.tv / bili2233.cn short link by following up to 3 HTTP 3xx redirects.
     */
    fun resolveShortLink(shortUrl: String): String? {
        var current = shortUrl
        repeat(3) {
            val conn = (URL(current).openConnection() as? HttpURLConnection) ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124.0.0.0 Mobile Safari/537.36"
                )
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                if (code in 300..399 && !location.isNullOrBlank()) {
                    val resolved = runCatching { URI(current).resolve(location).toString() }.getOrNull()
                        ?: return null
                    current = resolved
                    val nextHost = runCatching { URI(resolved).host?.lowercase() }.getOrNull()
                    if (nextHost == null || nextHost !in SHORT_LINK_HOSTS) {
                        return resolved
                    }
                } else {
                    return current
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return current
    }
}
