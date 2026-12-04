package com.phoneuse.model.manager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** GOLOS K39 (K2): a download whose file has not grown for more than a minute is said to have stopped. */
class StallWatchTest {
    @Test fun growingIsNeverStalled() {
        val w = StallWatch()
        var t = 0L
        var size = 0L
        repeat(100) {
            assertFalse(w.stalled(size, t))
            size += 1
            t += 30_000L
        }
    }

    @Test fun noGrowthForMoreThanAMinuteIsStalled() {
        val w = StallWatch()
        assertFalse(w.stalled(1000, 0))
        assertFalse(w.stalled(1000, 30_000))
        assertFalse("exactly a minute is not yet more than one", w.stalled(1000, 60_000))
        assertTrue(w.stalled(1000, 60_001))
        assertTrue(w.stalled(1000, 120_000))
        // One more byte starts the minute again.
        assertFalse(w.stalled(1001, 125_000))
        assertFalse(w.stalled(1001, 180_000))
        assertTrue(w.stalled(1001, 185_001))
    }

    @Test fun resetForgetsTheOldSize() {
        val w = StallWatch()
        w.stalled(5, 0)
        assertTrue(w.stalled(5, 70_000))
        w.reset()
        assertFalse(w.stalled(5, 70_000))
        assertTrue(w.stalled(5, 130_001))
    }

    @Test fun theLimitIsAMinuteAndTheScreenLooksOften() {
        assertTrue(StallWatch.STALL_MS == 60_000L)
        assertTrue(StallWatch.POLL_MS < StallWatch.STALL_MS)
    }
}
