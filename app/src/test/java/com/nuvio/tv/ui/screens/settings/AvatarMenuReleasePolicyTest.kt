package com.nuvio.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarMenuReleasePolicyTest {
    @Test fun orphanReleaseAndRepeatCannotActivateAvatar() {
        val sequence = AvatarMenuKeySequence()
        assertEquals(false, sequence.onUp(23))
        assertEquals(false, sequence.onDown(23, 1))
        assertEquals(false, sequence.onUp(23))
    }

    @Test fun pairedPressRepeatAndReleaseAreAcceptedExactlyOnce() {
        val sequence = AvatarMenuKeySequence()
        assertEquals(true, sequence.onDown(23, 0))
        assertEquals(true, sequence.onDown(23, 1))
        assertEquals(true, sequence.onUp(23))
        assertEquals(false, sequence.onUp(23))
    }

    @Test fun focusLossInvalidatesPendingPress() {
        val sequence = AvatarMenuKeySequence()
        assertEquals(true, sequence.onDown(23, 0))
        sequence.reset()
        assertEquals(false, sequence.onDown(23, 1))
        assertEquals(false, sequence.onUp(23))
    }

    @Test fun mismatchedReleaseCannotActivateAvatar() {
        val sequence = AvatarMenuKeySequence()
        assertEquals(true, sequence.onDown(23, 0))
        assertEquals(false, sequence.onUp(66))
        assertEquals(false, sequence.onUp(23))
    }

    @Test fun holdAndRepeatsDoNotOpenPopupBeforeRelease() {
        assertEquals(AvatarMenuReleaseAction.NONE, avatarMenuReleaseAction(false, false, false))
        assertEquals(AvatarMenuReleaseAction.NONE, avatarMenuReleaseAction(false, false, true))
    }

    @Test fun longReleaseOpensMenuWithoutExecutingFirstAction() {
        assertEquals(AvatarMenuReleaseAction.OPEN_MENU, avatarMenuReleaseAction(true, false, true))
    }

    @Test fun shortReleasePreservesProfileSwitch() {
        assertEquals(AvatarMenuReleaseAction.SWITCH_PROFILE, avatarMenuReleaseAction(true, false, false))
    }

    @Test fun canceledReleaseDoesNotOpenOrSwitch() {
        assertEquals(AvatarMenuReleaseAction.NONE, avatarMenuReleaseAction(true, true, true))
        assertEquals(AvatarMenuReleaseAction.NONE, avatarMenuReleaseAction(true, true, false))
    }
}
