package dev.aaa1115910.bv.player.cdn

/**
 * Detects chronic stalls on a live stream (single long buffering stall, frequent
 * rebuffering, or repeated `ERROR_CODE_BEHIND_LIVE_WINDOW` fall-offs) so the
 * player can rotate away from a congested CDN node instead of looping on it.
 */
internal class LiveStallDetector(
    private val maxRebufferCount: Int = 3,
    private val rebufferWindowMs: Long = 60_000L,
    private val singleBufferingTimeoutMs: Long = 8_000L,
    private val maxBehindLiveWindowCount: Int = 2,
    private val behindLiveWindowMs: Long = 90_000L,
) {
    private var hasBecomeReady = false
    private var bufferingStartedAtMs: Long? = null
    private val rebufferTimestamps = ArrayDeque<Long>()
    private val behindWindowTimestamps = ArrayDeque<Long>()

    /**
     * Records entry into `STATE_BUFFERING`.
     * Returns true when frequent mid-playback rebuffering alone already warrants
     * an immediate CDN line failover; otherwise the caller should arm a timeout
     * check for [singleBufferingTimeoutMs].
     */
    fun onBufferingStart(nowMs: Long): Boolean {
        if (bufferingStartedAtMs == null) {
            bufferingStartedAtMs = nowMs
        }
        if (!hasBecomeReady) {
            return false
        }
        pruneOld(rebufferTimestamps, nowMs, rebufferWindowMs)
        rebufferTimestamps.addLast(nowMs)
        return rebufferTimestamps.size >= maxRebufferCount
    }

    /** Records transition to `STATE_READY`, arming rebuffer counting and clearing the active stall timer. */
    fun onReady() {
        hasBecomeReady = true
        bufferingStartedAtMs = null
    }

    /** Cancels an active buffering stall without changing readiness history (e.g. user pause or stop). */
    fun onBufferingCancelled() {
        bufferingStartedAtMs = null
    }

    /** Returns true if the current buffering stretch has lasted at least [singleBufferingTimeoutMs]. */
    fun isTimedOut(nowMs: Long): Boolean {
        val startedAt = bufferingStartedAtMs ?: return false
        return nowMs - startedAt >= singleBufferingTimeoutMs
    }

    /**
     * Records an `ERROR_CODE_BEHIND_LIVE_WINDOW` occurrence.
     * The first occurrence within [behindLiveWindowMs] returns false so the player
     * can attempt a fast inline `seekToDefaultPosition() + prepare()`; repeated
     * occurrences within the window return true to escalate to a CDN line switch.
     */
    fun onBehindLiveWindow(nowMs: Long): Boolean {
        bufferingStartedAtMs = null
        pruneOld(behindWindowTimestamps, nowMs, behindLiveWindowMs)
        behindWindowTimestamps.addLast(nowMs)
        return behindWindowTimestamps.size >= maxBehindLiveWindowCount
    }

    fun reset() {
        hasBecomeReady = false
        bufferingStartedAtMs = null
        rebufferTimestamps.clear()
        behindWindowTimestamps.clear()
    }

    private fun pruneOld(queue: ArrayDeque<Long>, nowMs: Long, windowMs: Long) {
        while (queue.isNotEmpty() && nowMs - queue.first() > windowMs) {
            queue.removeFirst()
        }
    }
}
