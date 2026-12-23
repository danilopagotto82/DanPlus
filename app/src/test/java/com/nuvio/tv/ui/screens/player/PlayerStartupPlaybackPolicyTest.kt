package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStartupPlaybackPolicyTest {
    @Test fun advancingNoticeCannotCompleteRecoveryEvenAfterAnEarlierLongFile() {
        fun accepted(duration: Long, rejected: Boolean, tunnel: Boolean): Boolean {
            val notice = isPlaceholderPlayback(rejected, true, duration, 5_400_000L, 5_400_000L)
            return PlayerStartupPlaybackPolicy.acceptsRecoveryFrame(true, tunnel, notice, duration, true)
        }
        for (tunnel in listOf(false, true)) {
            assertFalse(accepted(8_000L, false, tunnel))
            assertFalse(accepted(130_000L, false, tunnel))
            assertFalse(accepted(5_400_000L, true, tunnel))
            assertTrue(accepted(5_400_000L, false, tunnel))
        }
    }

    @Test fun recoveryRequiresAFrameAndContentEvidence() {
        fun accepts(rendered: Boolean = true, tunnel: Boolean = false, rejected: Boolean = false,
            duration: Long = 600000L, advancing: Boolean = false) =
            PlayerStartupPlaybackPolicy.acceptsRecoveryFrame(rendered, tunnel, rejected, duration, advancing)
        assertFalse(accepts(rendered = false, advancing = true))
        assertFalse(accepts(tunnel = true))
        assertFalse(accepts(duration = 0))
        assertFalse(accepts(rejected = true, duration = 10000, advancing = true))
        assertTrue(accepts())
        assertTrue(accepts(tunnel = true, advancing = true))
        assertTrue(accepts(duration = -1, advancing = true))
    }


    private fun baseState(
        shouldEnforceAutoplayOnFirstReady: Boolean = true,
        hasRenderedFirstFrame: Boolean = false,
        userPausedManually: Boolean = false,
        startPaused: Boolean = false,
        isTunneledPlayback: Boolean = false,
    ) = PlayerStartupPlaybackPolicy.ReadyState(
        shouldEnforceAutoplayOnFirstReady = shouldEnforceAutoplayOnFirstReady,
        hasRenderedFirstFrame = hasRenderedFirstFrame,
        userPausedManually = userPausedManually,
        startPaused = startPaused,
        isTunneledPlayback = isTunneledPlayback,
    )

    @Test
    fun firstReadyColdStartPrimesDecoderWithoutPlay() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(baseState())

        assertFalse(transition.nextState.shouldEnforceAutoplayOnFirstReady)
        val action = transition.action as PlayerStartupPlaybackPolicy.ReadyAction.ColdStartPrime
        assertTrue(action.setPlayWhenReady)
        assertFalse(action.callPlay)
    }

    @Test
    fun firstReadyTunneledStartsPlaybackImmediately() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(
            baseState(isTunneledPlayback = true)
        )

        assertTrue(transition.nextState.hasRenderedFirstFrame)
        val action = transition.action as PlayerStartupPlaybackPolicy.ReadyAction.TunneledFirstReady
        assertTrue(action.setPlayWhenReady)
        assertTrue(action.callPlay)
    }

    @Test
    fun tunneledReadyAloneDoesNotEndDecoderStartupRecovery() {
        val ready = PlayerStartupPlaybackPolicy.onStateReady(baseState(isTunneledPlayback = true))
        val firstFrameMarked = ready.nextState.hasRenderedFirstFrame
        assertFalse(PlayerStartupPlaybackPolicy.hasPresentedPlayback(firstFrameMarked, tunneledFrameAssumed = true))
        assertTrue(PlayerStartupPlaybackPolicy.hasPresentedPlayback(firstFrameMarked, tunneledFrameAssumed = false))
        assertFalse(PlayerStartupPlaybackPolicy.hasPresentedPlayback(false, tunneledFrameAssumed = false))
    }

    @Test
    fun firstReadyStartPausedDoesNothing() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(
            baseState(startPaused = true)
        )

        assertEquals(PlayerStartupPlaybackPolicy.ReadyAction.None, transition.action)
    }

    @Test
    fun secondReadyBeforeFirstFrameResumesPlayback() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(
            baseState(
                shouldEnforceAutoplayOnFirstReady = false,
                hasRenderedFirstFrame = false,
            )
        )

        val action = transition.action as PlayerStartupPlaybackPolicy.ReadyAction.PreFirstFrameResume
        assertTrue(action.setPlayWhenReady)
        assertTrue(action.callPlay)
    }

    @Test
    fun secondReadyAfterFirstFrameCallsPlayOnly() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(
            baseState(
                shouldEnforceAutoplayOnFirstReady = false,
                hasRenderedFirstFrame = true,
            )
        )

        val action = transition.action as PlayerStartupPlaybackPolicy.ReadyAction.PostFirstFrameResume
        assertTrue(action.callPlay)
    }

    @Test
    fun userPausedAfterFirstReadyGateDoesNothing() {
        val transition = PlayerStartupPlaybackPolicy.onStateReady(
            baseState(
                shouldEnforceAutoplayOnFirstReady = false,
                hasRenderedFirstFrame = true,
                userPausedManually = true,
            )
        )

        assertEquals(PlayerStartupPlaybackPolicy.ReadyAction.None, transition.action)
    }
}
