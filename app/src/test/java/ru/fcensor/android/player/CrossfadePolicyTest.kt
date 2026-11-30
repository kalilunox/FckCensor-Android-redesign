package ru.fcensor.android.player

import org.junit.Assert.*
import org.junit.Test

class CrossfadePolicyTest {
    @Test fun equalPowerBlendNeverAddsAnUnexpectedLoudnessSpike() {
        for (step in 0..100) {
            val gains = crossfadeGains(step / 100f)
            assertEquals(1f, gains.outgoing * gains.outgoing + gains.incoming * gains.incoming, 0.0001f)
        }
        assertEquals(1f, crossfadeGains(-1f).outgoing, 0f)
        assertEquals(1f, crossfadeGains(2f).incoming, 0f)
    }
    @Test fun sleepRepeatPauseOrUnpreparedNeighborPreventTransition() {
        fun allowed(playing: Boolean = true, repeatOne: Boolean = false, sleep: Boolean = false,
                    deadline: Long = 0, ready: Boolean = true, different: Boolean = true) = canStartCrossfade(
            playing, repeatOne, sleep, deadline, 10_000, 180_000, 177_000, 4_000, ready, different)
        assertTrue(allowed())
        assertFalse(allowed(playing = false)); assertFalse(allowed(repeatOne = true))
        assertFalse(allowed(sleep = true)); assertFalse(allowed(deadline = 12_000))
        assertFalse(allowed(ready = false)); assertFalse(allowed(different = false))
        assertTrue(allowed(deadline = 30_000))
    }
    @Test fun fadeIsBoundedForShortSongsAndDisabledSetting() {
        assertEquals(0L, crossfadeDurationMs(0, 180_000))
        assertEquals(3_000L, crossfadeDurationMs(12, 6_000))
        assertEquals(12_000L, crossfadeDurationMs(30, 180_000))
        assertEquals(0L, crossfadeDurationMs(5, -1))
        assertEquals(1_500L, crossfadeDurationMs(12, 180_000, 3_000))
        assertEquals(0L, crossfadeDurationMs(12, 180_000, -1))
    }
}
