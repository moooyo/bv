package dev.aaa1115910.bv.player.cdn

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveStallDetectorTest {
    private fun detector() = LiveStallDetector(
        maxRebufferCount = 3,
        rebufferWindowMs = 60_000L,
        singleBufferingTimeoutMs = 8_000L,
        maxBehindLiveWindowCount = 2,
        behindLiveWindowMs = 90_000L,
    )

    @Test
    fun `initial open stall times out after singleBufferingTimeoutMs`() {
        val d = detector()
        assertFalse(d.onBufferingStart(1_000L))
        assertFalse(d.isTimedOut(8_999L))
        assertTrue(d.isTimedOut(9_000L))
    }

    @Test
    fun `ready clears active stall timer and arms rebuffer counter`() {
        val d = detector()
        assertFalse(d.onBufferingStart(0L))
        d.onReady()
        assertFalse(d.isTimedOut(30_000L))

        assertFalse(d.onBufferingStart(10_000L))
        d.onReady()
        assertFalse(d.onBufferingStart(25_000L))
        d.onReady()
        assertTrue(d.onBufferingStart(40_000L))
    }

    @Test
    fun `rebuffer events outside window are pruned`() {
        val d = detector()
        d.onReady()
        assertFalse(d.onBufferingStart(0L))
        d.onReady()
        assertFalse(d.onBufferingStart(10_000L))
        d.onReady()
        assertFalse(d.onBufferingStart(70_000L))
    }

    @Test
    fun `first behind live window retries inline and second within window escalates`() {
        val d = detector()
        d.onReady()
        assertFalse(d.onBehindLiveWindow(10_000L))
        assertTrue(d.onBehindLiveWindow(80_000L))

        d.reset()
        assertFalse(d.onBehindLiveWindow(100_000L))
        assertFalse(d.onBehindLiveWindow(200_000L))
    }

    @Test
    fun `cancelled buffering clears timeout`() {
        val d = detector()
        d.onReady()
        assertFalse(d.onBufferingStart(1_000L))
        d.onBufferingCancelled()
        assertFalse(d.isTimedOut(20_000L))
    }
}
