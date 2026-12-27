package dev.aaa1115910.bv.repository

import dev.aaa1115910.bv.player.entity.SponsorBlockCategory
import dev.aaa1115910.bv.player.entity.SponsorBlockSegment
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fetches community skip segments from Re:BilibiliSponsorBlock (BiliFlashDrop)
 * compatible servers using the k-anonymity 4-hex SHA-256 prefix endpoint.
 */
object SponsorBlockRepository {
    private val logger = KotlinLogging.logger { }

    private const val SERVER_LIST_URL = "https://nkbe.top/bilisponsorblock/servers.v4.json"

    // Official Re:BilibiliSponsorBlock primary nodes + verified low-latency mirrors
    // (sourced from BilibiliSponsorBlock/server_list schema v4).
    private val defaultServers = listOf(
        "https://bsb.mugendaimewtype.com",
        "https://bsb.prts.cc",
        "https://bsb.zengjt.com",
        "https://bsb.rhinelab.top",
    )

    private const val CACHE_TTL_MS = 10 * 60 * 1000L
    private const val MAX_CACHE_ENTRIES = 32
    private const val MIN_SEGMENT_DURATION_MS = 500L

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serverListRefreshStarted = AtomicBoolean(false)

    @Volatile
    private var activeServers: List<String> = defaultServers

    private val client by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 2_500
                requestTimeoutMillis = 3_500
                socketTimeoutMillis = 2_500
            }
        }
    }

    @Volatile
    private var preferredServerIndex = 0

    private data class CacheEntry(
        val fetchedAtMs: Long,
        val videos: List<HashedVideoSegmentsDto>,
    )

    private val cacheLock = Any()
    private val prefixCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    @Serializable
    internal data class ServerListV4Dto(
        val schemaVersion: Int = 0,
        val servers: List<ServerNodeDto> = emptyList(),
    )

    @Serializable
    internal data class ServerNodeDto(
        val url: String = "",
        val role: String = "",
    )

    @Serializable
    internal data class HashedVideoSegmentsDto(
        val videoID: String = "",
        val segments: List<SegmentDto> = emptyList(),
    )

    @Serializable
    internal data class SegmentDto(
        @SerialName("UUID")
        val uuid: String = "",
        val category: String = "",
        val actionType: String = "",
        val segment: List<Double> = emptyList(),
        val cid: String? = null,
    )

    suspend fun fetchSkipSegments(bvid: String, cid: Long): List<SponsorBlockSegment> {
        val trimmedBvid = bvid.trim()
        if (trimmedBvid.isEmpty()) return emptyList()

        triggerServerListRefreshOnce()

        val hashPrefix = sha256Prefix4(trimmedBvid)
        val cached = getCached(hashPrefix)
        val videos = cached ?: fetchPrefixFromNodes(hashPrefix)?.also { putCached(hashPrefix, it) }
            ?: return emptyList()

        return filterSegmentsForVideo(videos, trimmedBvid, cid)
    }

    internal fun parseServerListV4(body: String): List<String> {
        if (body.isBlank()) return emptyList()
        val parsed = runCatching { json.decodeFromString<ServerListV4Dto>(body) }.getOrNull()
            ?: return emptyList()
        val primary = mutableListOf<String>()
        val others = mutableListOf<String>()
        for (node in parsed.servers) {
            val cleaned = node.url.trim().trimEnd('/')
            if (!cleaned.startsWith("https://") || cleaned.length <= "https://".length) continue
            if (node.role.equals("primary", ignoreCase = true)) {
                primary.add(cleaned)
            } else {
                others.add(cleaned)
            }
        }
        return (primary + others).distinct()
    }

    private fun triggerServerListRefreshOnce() {
        if (!serverListRefreshStarted.compareAndSet(false, true)) return
        refreshScope.launch {
            runCatching {
                val response = client.get(SERVER_LIST_URL) {
                    header("User-Agent", "BV/SponsorBlock")
                }
                if (response.status == HttpStatusCode.OK) {
                    val discovered = parseServerListV4(response.bodyAsText())
                    if (discovered.isNotEmpty()) {
                        val merged = (defaultServers + discovered).distinct()
                        activeServers = merged
                        logger.info { "Refreshed SponsorBlock server list: ${merged.size} nodes" }
                    }
                }
            }.onFailure {
                logger.debug { "SponsorBlock server list refresh skipped: ${it.message}" }
            }
        }
    }

    internal fun sha256Prefix4(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(4) {
            for (i in 0 until 2) {
                val b = digest[i].toInt() and 0xFF
                append("0123456789abcdef"[b ushr 4])
                append("0123456789abcdef"[b and 0x0F])
            }
        }
    }

    internal fun parseHashedResponse(body: String): List<HashedVideoSegmentsDto> {
        if (body.isBlank()) return emptyList()
        return json.decodeFromString<List<HashedVideoSegmentsDto>>(body)
    }

    internal fun filterSegmentsForVideo(
        videos: List<HashedVideoSegmentsDto>,
        bvid: String,
        cid: Long,
    ): List<SponsorBlockSegment> {
        val matched = videos.firstOrNull { it.videoID.equals(bvid, ignoreCase = false) }
            ?: return emptyList()

        return matched.segments
            .asSequence()
            .mapNotNull { dto ->
                val isSkip = dto.actionType.equals("skip", ignoreCase = true)
                val isPoi = dto.actionType.equals("poi", ignoreCase = true)
                if (!isSkip && !isPoi) return@mapNotNull null

                val category = SponsorBlockCategory.fromApiName(dto.category) ?: return@mapNotNull null
                if (isPoi && !category.isPoi) return@mapNotNull null
                if (isSkip && category.isPoi) return@mapNotNull null

                if (dto.segment.size < 2) return@mapNotNull null
                val startMs = (dto.segment[0] * 1000.0).toLong().coerceAtLeast(0L)
                val endMs = if (isPoi) {
                    startMs
                } else {
                    (dto.segment[1] * 1000.0).toLong().also { end ->
                        if (end - startMs < MIN_SEGMENT_DURATION_MS) return@mapNotNull null
                    }
                }

                val segmentCid = dto.cid?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull()?.takeIf { it > 0L }
                if (segmentCid != null && cid > 0L && segmentCid != cid) return@mapNotNull null

                val id = dto.uuid.ifBlank { "${category.apiName}:$startMs:$endMs" }
                SponsorBlockSegment(
                    uuid = id,
                    category = category,
                    actionType = dto.actionType,
                    startMs = startMs,
                    endMs = endMs,
                    cid = segmentCid,
                )
            }
            .sortedBy { it.startMs }
            .toList()
    }

    private fun getCached(prefix: String): List<HashedVideoSegmentsDto>? {
        val now = System.currentTimeMillis()
        synchronized(cacheLock) {
            val entry = prefixCache[prefix] ?: return null
            if (now - entry.fetchedAtMs > CACHE_TTL_MS) {
                prefixCache.remove(prefix)
                return null
            }
            return entry.videos
        }
    }

    private fun putCached(prefix: String, videos: List<HashedVideoSegmentsDto>) {
        synchronized(cacheLock) {
            prefixCache[prefix] = CacheEntry(System.currentTimeMillis(), videos)
        }
    }

    private suspend fun fetchPrefixFromNodes(hashPrefix: String): List<HashedVideoSegmentsDto>? {
        val servers = activeServers
        val count = servers.size
        if (count == 0) return null
        val start = preferredServerIndex.coerceIn(0, count - 1)
        for (offset in 0 until count) {
            val index = (start + offset) % count
            val baseUrl = servers[index]
            val url = "$baseUrl/api/skipSegments/$hashPrefix"
            try {
                val response = client.get(url) {
                    header("User-Agent", "BV/SponsorBlock")
                }
                when (response.status) {
                    HttpStatusCode.OK -> {
                        val parsed = parseHashedResponse(response.bodyAsText())
                        preferredServerIndex = index
                        return parsed
                    }
                    HttpStatusCode.NotFound -> {
                        preferredServerIndex = index
                        return emptyList()
                    }
                    else -> {
                        logger.debug { "SponsorBlock node $baseUrl returned ${response.status}" }
                    }
                }
            } catch (e: Exception) {
                logger.debug { "SponsorBlock node $baseUrl failed: ${e.message}" }
            }
        }
        return null
    }
}
