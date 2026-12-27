package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.ui.screens.home.nextUpDelayMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignatureStabilityTest {
    private val stalled = PlayerStallWatchdogPolicy.Input(
        bufferedPositionMs = 90_000L, playheadMs = 32_000L, durationMs = 120_000L,
        stalledForMs = 15_000L, loading = false
    )

    @Test fun stoppedLoaderRecoversAtPlayhead() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.RecoverHere(32_000L),
            PlayerStallWatchdogPolicy.evaluate(stalled))
    }

    @Test fun pauseOrBackgroundResetsClock() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.ResetClock,
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(eligible = false)))
        assertEquals(PlayerStallWatchdogPolicy.Decision.KeepWaiting,
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(stalledForMs = 14_999L)))
    }

    @Test fun noBlindRebuildOnEmptyBufferOrUnknownDuration() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.SkipBufferedNotAhead,
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(bufferedPositionMs = stalled.playheadMs)))
        assertEquals(PlayerStallWatchdogPolicy.Decision.SkipUnknownDuration,
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(durationMs = -1L)))
    }

    @Test fun noRebuildLoopNearSamePosition() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.AlreadyTried,
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(lastRecoveryMs = 31_800L)))
        assertEquals(PlayerStallWatchdogPolicy.Decision.RecoverHere(32_000L),
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(lastRecoveryMs = 10_000L)))
    }

    @Test fun activeDownloadRetainsRangeRecovery() {
        assertEquals(PlayerStallWatchdogPolicy.Decision.SeekPastBufferedEdge(90_250L),
            PlayerStallWatchdogPolicy.evaluate(stalled.copy(loading = true)))
    }

    @Test fun sameSourceKeepsBudgetAndNewSourceResetsIt() {
        val gate = PlaybackRecoveryGate()
        gate.begin("one", emptyMap())
        gate.lastStallRecoveryMs = 32_000L
        gate.begin("one", emptyMap())
        assertEquals(32_000L, gate.lastStallRecoveryMs ?: -1L)
        gate.begin("two", emptyMap())
        assertNull(gate.lastStallRecoveryMs)
    }

    @Test fun releaseDeadlineRespectsClockAndCapsLongSleeps() {
        assertEquals(0L, nextUpDelayMs(500L, 500L))
        assertEquals(0L, nextUpDelayMs(450L, 500L))
        assertEquals(1L, nextUpDelayMs(501L, 500L))
        assertEquals(900_000L, nextUpDelayMs(2_000_000L, 500L))
    }
}
