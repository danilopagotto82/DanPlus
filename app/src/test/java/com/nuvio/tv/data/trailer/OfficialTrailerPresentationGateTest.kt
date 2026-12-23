package com.nuvio.tv.data.trailer

import org.junit.Assert.*
import org.junit.Test

class OfficialTrailerPresentationGateTest {
    private val owner = OfficialTrailerUiOwner("profile", 2L, "tt123", 7L)
    private val selection = OfficialTrailerUiSelection(owner,
        OfficialTrailerDiscovery.Candidate("AbCdEfGhI12", "Trailer",
            OfficialTrailerDiscovery.Language.BR_AUDIO_METADATA))
    private fun allows(
        expected: OfficialTrailerUiOwner = owner,
        selected: OfficialTrailerUiSelection? = selection,
        inputs: List<Boolean> = List(6) { true }
    ) = OfficialTrailerPresentationGate.allows(expected, selected,
        inputs[0], inputs[1], inputs[2], inputs[3], inputs[4], inputs[5])

    @Test fun profilePreferencesRequireBothCurrentSettingsAndIdentity() {
        val ready = OfficialTrailerProfilePreferences(1, 2L, 3L, true, true)
        assertTrue(ready.allows(1, 2L, 3L))
        assertFalse(ready.allows(2, 2L, 3L))
        assertFalse(ready.allows(1, 4L, 3L))
        assertFalse(ready.allows(1, 2L, 4L))
        assertFalse(ready.copy(useTrailers = false).allows(1, 2L, 3L))
        assertFalse(ready.copy(youtube = false).allows(1, 2L, 3L))
    }

    @Test fun admitsOnlyMatchingVisibleAuthorizedOwner() {
        assertTrue(allows())
        assertFalse(allows(selected = null))
        assertFalse(allows(selected = selection.copy(candidate = selection.candidate.copy(id = "bad"))))
    }

    @Test fun everyRevocationOrVisibilityGateFailsClosed() {
        repeat(6) { blocked ->
            assertFalse(allows(inputs = List(6) { it != blocked }))
        }
    }

    @Test fun staleProfileItemOrRequestNeverShowsPreviousTrailer() {
        val stale = listOf(owner.copy(profileId = "other"), owner.copy(profileRevision = 3),
            owner.copy(itemId = "tt456"), owner.copy(requestRevision = 8))
        stale.forEach { assertFalse(allows(expected = it)) }
        assertFalse(allows(expected = owner.copy(profileId = "")))
    }
}
