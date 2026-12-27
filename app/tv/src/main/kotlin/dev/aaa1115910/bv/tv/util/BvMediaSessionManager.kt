package dev.aaa1115910.bv.tv.util

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Publishes BV's TV playback state, cover artwork Bitmap, Up Next queue, and quick
 * custom actions to Android's system MediaSession so external controllers
 * (companion remotes, Dynamic Island, media keys, CEC) stay in sync.
 */
class BvMediaSessionManager(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val onFastForward: () -> Unit,
    private val onRewind: () -> Unit,
    private val onSetPlaybackSpeed: (Float) -> Unit,
    private val onSkipToNext: () -> Unit,
    private val onSkipToPrevious: () -> Unit,
    private val onSkipToQueueItem: (Long) -> Unit = {},
    private val onCustomAction: (String) -> Unit = {},
) {
    data class QueueItemSpec(
        val queueId: Long,
        val title: String,
        val subtitle: String? = null,
    )

    data class CustomActionSpec(
        val id: String,
        val label: String,
        val active: Boolean = false,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val artworkExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "BvMediaSessionArtwork").apply { isDaemon = true }
    }
    private val session = MediaSession(context.applicationContext, SESSION_TAG)

    private var released = false
    private var lastTitle: String = ""
    private var lastSubtitle: String = ""
    private var lastDurationMs: Long = Long.MIN_VALUE
    private var lastArtworkUrl: String = ""
    private var lastFallbackArtworkUrl: String = ""

    private var cachedArtworkUrl: String? = null
    private var cachedArtworkBitmap: Bitmap? = null
    private var artworkGeneration: Long = 0L

    private var hasQueue: Boolean = false
    private var currentActiveQueueId: Long = MediaSession.QueueItem.UNKNOWN_ID.toLong()
    private var lastQueueSignature: String = ""
    private var currentCustomActions: List<CustomActionSpec> = emptyList()

    private var hasPlaybackSnapshot: Boolean = false
    private var lastIsPlaying: Boolean = false
    private var lastIsBuffering: Boolean = false
    private var lastPositionMs: Long = 0L
    private var lastBufferedPositionMs: Long = 0L
    private var lastSpeed: Float = 1.0f
    private var lastIsLive: Boolean = false
    private var lastCanSkipNext: Boolean = false
    private var lastCanSkipPrevious: Boolean = false

    private fun isBluetoothAvrcpController(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        val info = runCatching { session.currentControllerInfo }.getOrNull() ?: return false
        return info.uid == BLUETOOTH_UID ||
            info.packageName == "com.android.bluetooth" ||
            info.packageName == "com.google.android.bluetooth"
    }

    init {
        session.setCallback(
            object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    if (isBluetoothAvrcpController()) {
                        @Suppress("DEPRECATION")
                        val keyEvent = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
                        val keyCode = keyEvent?.keyCode
                        if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                            keyCode == KeyEvent.KEYCODE_MEDIA_STOP ||
                            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        ) {
                            Log.i(TAG, "Ignoring Bluetooth AVRCP media button keyCode=$keyCode")
                            return true
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }

                override fun onPlay() {
                    if (!released) this@BvMediaSessionManager.onPlay()
                }

                override fun onPause() {
                    if (isBluetoothAvrcpController()) {
                        Log.i(TAG, "Ignoring Bluetooth AVRCP onPause")
                        return
                    }
                    if (!released) this@BvMediaSessionManager.onPause()
                }

                override fun onStop() {
                    if (isBluetoothAvrcpController()) {
                        Log.i(TAG, "Ignoring Bluetooth AVRCP onStop")
                        return
                    }
                    if (!released) this@BvMediaSessionManager.onPause()
                }

                override fun onSeekTo(pos: Long) {
                    if (!released) this@BvMediaSessionManager.onSeekTo(pos.coerceAtLeast(0L))
                }

                override fun onFastForward() {
                    if (!released) this@BvMediaSessionManager.onFastForward()
                }

                override fun onRewind() {
                    if (!released) this@BvMediaSessionManager.onRewind()
                }

                override fun onSetPlaybackSpeed(speed: Float) {
                    if (!released && speed.isFinite() && speed in MIN_SPEED..MAX_SPEED) {
                        this@BvMediaSessionManager.onSetPlaybackSpeed(speed)
                    }
                }

                override fun onSkipToNext() {
                    if (!released) this@BvMediaSessionManager.onSkipToNext()
                }

                override fun onSkipToPrevious() {
                    if (!released) this@BvMediaSessionManager.onSkipToPrevious()
                }

                override fun onSkipToQueueItem(id: Long) {
                    if (!released) this@BvMediaSessionManager.onSkipToQueueItem(id)
                }

                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (!released && action.isNotBlank()) {
                        this@BvMediaSessionManager.onCustomAction(action)
                    }
                }
            },
            mainHandler
        )
        session.isActive = true
    }

    fun updateMetadata(
        title: String,
        subtitle: String,
        durationMs: Long,
        isLive: Boolean,
        artworkUrl: String = "",
        fallbackArtworkUrl: String = "",
    ) {
        if (released) return
        val normalizedDuration = if (isLive) -1L else durationMs.coerceAtLeast(0L)
        val primaryArt = normalizeImageUrl(artworkUrl)
        val fallbackArt = normalizeImageUrl(fallbackArtworkUrl)
        if (
            title == lastTitle &&
            subtitle == lastSubtitle &&
            normalizedDuration == lastDurationMs &&
            primaryArt == lastArtworkUrl &&
            fallbackArt == lastFallbackArtworkUrl
        ) {
            return
        }
        lastTitle = title
        lastSubtitle = subtitle
        lastDurationMs = normalizedDuration
        lastArtworkUrl = primaryArt
        lastFallbackArtworkUrl = fallbackArt

        val candidateUrls = listOf(primaryArt, fallbackArt).filter { it.isNotEmpty() }.distinct()
        val reusableBitmap = cachedArtworkBitmap?.takeIf {
            !it.isRecycled && cachedArtworkUrl != null && cachedArtworkUrl in candidateUrls
        }

        applyMetadata(
            title = title,
            subtitle = subtitle,
            durationMs = normalizedDuration,
            artworkUri = candidateUrls.firstOrNull().orEmpty(),
            artworkBitmap = reusableBitmap,
        )

        if (reusableBitmap != null || candidateUrls.isEmpty()) {
            return
        }

        val gen = ++artworkGeneration
        artworkExecutor.execute {
            val loaded = fetchFirstArtwork(candidateUrls)
            mainHandler.post {
                if (released || gen != artworkGeneration) {
                    loaded?.second?.recycle()
                    return@post
                }
                if (loaded != null) {
                    val (resolvedUrl, bitmap) = loaded
                    val oldBitmap = cachedArtworkBitmap
                    cachedArtworkUrl = resolvedUrl
                    cachedArtworkBitmap = bitmap
                    if (oldBitmap != null && oldBitmap !== bitmap && !oldBitmap.isRecycled) {
                        oldBitmap.recycle()
                    }
                    applyMetadata(
                        title = lastTitle,
                        subtitle = lastSubtitle,
                        durationMs = lastDurationMs,
                        artworkUri = resolvedUrl,
                        artworkBitmap = bitmap,
                    )
                }
            }
        }
    }

    private fun applyMetadata(
        title: String,
        subtitle: String,
        durationMs: Long,
        artworkUri: String,
        artworkBitmap: Bitmap?,
    ) {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
            .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
        if (artworkUri.isNotEmpty()) {
            builder
                .putString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, artworkUri)
                .putString(MediaMetadata.METADATA_KEY_ART_URI, artworkUri)
        }
        if (artworkBitmap != null && !artworkBitmap.isRecycled) {
            builder
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artworkBitmap)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, artworkBitmap)
        }
        session.setMetadata(builder.build())
    }

    fun updateQueue(
        items: List<QueueItemSpec>,
        activeQueueId: Long = MediaSession.QueueItem.UNKNOWN_ID.toLong(),
        queueTitle: String = "",
    ) {
        if (released) return
        val sig = buildString {
            for (item in items) {
                append(item.queueId).append('|').append(item.title).append('|').append(item.subtitle.orEmpty()).append('\n')
            }
            append("active=").append(activeQueueId).append('|').append(queueTitle)
        }
        if (sig == lastQueueSignature) return
        lastQueueSignature = sig

        val queueItems = items.map { item ->
            val desc = MediaDescription.Builder()
                .setMediaId(item.queueId.toString())
                .setTitle(item.title)
                .apply {
                    item.subtitle?.takeIf { it.isNotBlank() }?.let { setSubtitle(it) }
                }
                .build()
            MediaSession.QueueItem(desc, item.queueId)
        }

        hasQueue = queueItems.isNotEmpty()
        currentActiveQueueId = if (hasQueue) activeQueueId else MediaSession.QueueItem.UNKNOWN_ID.toLong()
        session.setQueue(if (hasQueue) queueItems else null)
        if (queueTitle.isNotBlank()) {
            session.setQueueTitle(queueTitle)
        }
        if (hasPlaybackSnapshot) {
            emitPlaybackState()
        }
    }

    fun updateCustomActions(actions: List<CustomActionSpec>) {
        if (released) return
        if (actions == currentCustomActions) return
        currentCustomActions = actions
        if (hasPlaybackSnapshot) {
            emitPlaybackState()
        }
    }

    fun updatePlaybackState(
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        bufferedPositionMs: Long,
        speed: Float,
        isLive: Boolean,
        canSkipNext: Boolean,
        canSkipPrevious: Boolean,
    ) {
        if (released) return
        hasPlaybackSnapshot = true
        lastIsPlaying = isPlaying
        lastIsBuffering = isBuffering
        lastPositionMs = positionMs
        lastBufferedPositionMs = bufferedPositionMs
        lastSpeed = speed
        lastIsLive = isLive
        lastCanSkipNext = canSkipNext
        lastCanSkipPrevious = canSkipPrevious
        emitPlaybackState()
    }

    private fun emitPlaybackState() {
        val state = when {
            lastIsBuffering -> PlaybackState.STATE_BUFFERING
            lastIsPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }

        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP

        if (!lastIsLive) {
            actions = actions or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_REWIND or
                PlaybackState.ACTION_SET_PLAYBACK_SPEED
        }
        if (lastCanSkipNext) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        }
        if (lastCanSkipPrevious) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }
        if (hasQueue) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM
        }

        val effectiveSpeed = if (state == PlaybackState.STATE_PLAYING) {
            lastSpeed.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        } else {
            0f
        }

        val builder = PlaybackState.Builder()
            .setActions(actions)
            .setState(state, lastPositionMs.coerceAtLeast(0L), effectiveSpeed)
            .setBufferedPosition(lastBufferedPositionMs.coerceAtLeast(0L))
        if (currentActiveQueueId != MediaSession.QueueItem.UNKNOWN_ID.toLong()) {
            builder.setActiveQueueItemId(currentActiveQueueId)
        }
        for (action in currentCustomActions) {
            val extras = Bundle().apply { putBoolean("active", action.active) }
            builder.addCustomAction(
                PlaybackState.CustomAction.Builder(action.id, action.label, android.R.drawable.ic_menu_manage)
                    .setExtras(extras)
                    .build()
            )
        }
        session.setPlaybackState(builder.build())
    }

    fun release() {
        if (released) return
        released = true
        artworkGeneration++
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_STOPPED, 0L, 0f)
                .build()
        )
        session.setQueue(null)
        session.isActive = false
        session.release()
        cachedArtworkBitmap?.takeIf { !it.isRecycled }?.recycle()
        cachedArtworkBitmap = null
        cachedArtworkUrl = null
        artworkExecutor.shutdownNow()
    }

    private fun fetchFirstArtwork(urls: List<String>): Pair<String, Bitmap>? {
        for (url in urls) {
            val bitmap = downloadAndDecodeBitmap(url)
            if (bitmap != null) return url to bitmap
        }
        return null
    }

    private fun downloadAndDecodeBitmap(rawUrl: String): Bitmap? {
        return runCatching {
            val bytes = downloadBytesWithRedirects(rawUrl) ?: return null
            if (bytes.isEmpty()) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null

            var sampleSize = 1
            while (max(srcW / sampleSize, srcH / sampleSize) > MAX_ARTWORK_DIM_PX * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
            val maxEdge = max(decoded.width, decoded.height)
            if (maxEdge <= MAX_ARTWORK_DIM_PX) return decoded

            val scale = MAX_ARTWORK_DIM_PX.toFloat() / maxEdge.toFloat()
            val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        }.onFailure {
            Log.d(TAG, "Artwork fetch failed for $rawUrl: ${it.message}")
        }.getOrNull()
    }

    private fun downloadBytesWithRedirects(startUrl: String): ByteArray? {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val conn = (URL(currentUrl).openConnection() as? HttpURLConnection) ?: return null
            try {
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
                conn.setRequestProperty("Referer", "https://www.bilibili.com/")

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) return null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    return@repeat
                }
                if (code !in 200..299) return null

                conn.inputStream.use { input ->
                    val buffer = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(chunk)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_ARTWORK_BYTES) return null
                        buffer.write(chunk, 0, read)
                    }
                    return buffer.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    companion object {
        const val ACTION_TOGGLE_DANMAKU = "toggle_danmaku"

        private const val TAG = "BvMediaSession"
        private const val SESSION_TAG = "BvVideoPlayer"
        private const val BLUETOOTH_UID = 1002
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 4.0f
        private const val MAX_ARTWORK_DIM_PX = 512
        private const val MAX_ARTWORK_BYTES = 5 * 1024 * 1024
        private const val MAX_REDIRECTS = 3
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val READ_TIMEOUT_MS = 5_000
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        internal fun normalizeImageUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("//")) return "https:$trimmed"
            if (trimmed.startsWith("http://")) return "https://${trimmed.removePrefix("http://")}"
            if (trimmed.startsWith("https://")) return trimmed
            return ""
        }
    }
}
