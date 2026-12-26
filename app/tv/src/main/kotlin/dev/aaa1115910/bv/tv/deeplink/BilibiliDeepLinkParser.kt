package dev.aaa1115910.bv.tv.deeplink

import dev.aaa1115910.biliapi.util.AvBvConverter
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

sealed interface BilibiliDeepLinkTarget {
    data class Video(val aid: Long) : BilibiliDeepLinkTarget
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

    private val BILIBILI_WEB_HOSTS = setOf("bilibili.com", "www.bilibili.com", "m.bilibili.com")
    private val SHORT_LINK_HOSTS = setOf("b23.tv", "bili2233.cn")

    fun parse(rawUrl: String): BilibiliDeepLinkTarget? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotBlank() }

        return when (scheme) {
            "http", "https" -> parseWebUri(trimmed, host, segments)
            "bilibili" -> parseCustomSchemeUri(host, segments)
            else -> null
        }
    }

    private fun parseWebUri(
        rawUrl: String,
        host: String,
        segments: List<String>
    ): BilibiliDeepLinkTarget? {
        if (host == "live.bilibili.com") {
            return BilibiliDeepLinkTarget.LiveRoom(rawUrl)
        }

        if (host in SHORT_LINK_HOSTS) {
            val first = segments.firstOrNull() ?: return null
            parseToken(first)?.let { return it }
            return BilibiliDeepLinkTarget.ShortLink(rawUrl)
        }

        if (host in BILIBILI_WEB_HOSTS) {
            val videoIdx = segments.indexOf("video")
            if (videoIdx >= 0 && videoIdx + 1 < segments.size) {
                return parseVideoId(segments[videoIdx + 1])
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
        segments: List<String>
    ): BilibiliDeepLinkTarget? {
        return when (host) {
            "video" -> segments.firstOrNull()?.let { token ->
                parseVideoId(token) ?: token.takeIf { DIGITS_REGEX.matches(it) }?.toLongOrNull()
                    ?.takeIf { it > 0 }?.let { BilibiliDeepLinkTarget.Video(it) }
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

    private fun parseToken(token: String): BilibiliDeepLinkTarget? {
        return parseVideoId(token) ?: parseSeasonId(token)
    }

    private fun parseVideoId(token: String): BilibiliDeepLinkTarget.Video? {
        if (BVID_REGEX.matches(token)) {
            val aid = runCatching { AvBvConverter.bv2av(token) }.getOrNull() ?: return null
            if (aid > 0L) return BilibiliDeepLinkTarget.Video(aid)
        }
        val avMatch = AVID_REGEX.matchEntire(token)
        if (avMatch != null) {
            val aid = avMatch.groupValues[1].toLongOrNull() ?: return null
            if (aid > 0L) return BilibiliDeepLinkTarget.Video(aid)
        }
        return null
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
