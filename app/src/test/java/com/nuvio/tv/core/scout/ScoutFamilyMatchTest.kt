package com.nuvio.tv.core.scout

import org.junit.Assert.*
import org.junit.Test

class ScoutFamilyMatchTest {
    private val title = requireNotNull(FamilyTitleKey.exact("tt123", "movie"))
    private val tv = requireNotNull(FamilyTitleKey.exact("tt123", "series"))
    private fun member(id: Int, saved: Set<FamilyTitleKey> = emptySet(), watched: Set<FamilyTitleKey> = emptySet(),
        liked: Set<FamilyTitleKey> = emptySet(), consent: Boolean = true) = FamilyMatchInput(id, consent, saved, watched, liked)
    @Test fun savedMatchOnlyBetweenConsentingProfiles() {
        val result = ScoutFamilyMatch.compare(1, listOf(member(1, setOf(title)), member(2, setOf(title)),
            member(3, setOf(title), consent = false)), setOf(title)).single()
        assertEquals(setOf(1, 2), result.savedBy)
        assertTrue(result.likedBy.isEmpty())
    }
    @Test fun likesRequireWatchedAndPositiveRating() {
        val people = listOf(member(1, watched = setOf(title), liked = setOf(title)),
            member(2, watched = setOf(title), liked = setOf(title)), member(3, liked = setOf(title)))
        assertEquals(setOf(1, 2), ScoutFamilyMatch.compare(1, people, setOf(title)).single().likedBy)
        assertTrue(ScoutFamilyMatch.compare(3, people, setOf(title)).isEmpty())
    }
    @Test fun ratingAllowlistAndIdentityAreMandatory() {
        val people = listOf(member(1, setOf(title)), member(2, setOf(tv)))
        assertTrue(ScoutFamilyMatch.compare(1, people, setOf(title, tv)).isEmpty())
        assertTrue(ScoutFamilyMatch.compare(1, listOf(member(1, setOf(title)), member(2, setOf(title))), emptySet()).isEmpty())
        assertNull(FamilyTitleKey.exact("Some Film", "movie"))
    }
    @Test fun duplicateProfileOrNoConsentFailsClosed() {
        assertTrue(ScoutFamilyMatch.compare(1, listOf(member(1, setOf(title)), member(1, setOf(title))), setOf(title)).isEmpty())
        assertTrue(ScoutFamilyMatch.compare(1, listOf(member(1, setOf(title), consent = false), member(2, setOf(title))), setOf(title)).isEmpty())
    }
}
