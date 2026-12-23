package com.nuvio.tv.core.scout

import org.junit.Assert.*
import org.junit.Test

class FamilyMatchSessionTest {
    private val a = FamilyParticipant(1,"a")
    private val b = FamilyParticipant(2,"b")
    private val c = FamilyParticipant(3,"c")
    private val scope = FamilySessionScope("account",1)
    private val eligible = setOf(a,b,c)
    private val movie = requireNotNull(FamilyTitleKey.exact("tt1","movie"))
    private val other = requireNotNull(FamilyTitleKey.exact("tt2","movie"))
    private fun input(p: FamilyParticipant, titles: Set<FamilyTitleKey> = setOf(movie), watched: Set<FamilyTitleKey> = emptySet(), liked: Set<FamilyTitleKey> = emptySet()) =
        FamilyMatchInput(p.slot,true,titles,watched,liked)
    private fun seed(s: FamilyMatchSession) {
        assertTrue(s.publish(scope,a,input(a),eligible,10,true))
        assertTrue(s.publish(scope,b,input(b),eligible,10,true))
    }
    @Test fun restrictsUnknownPinLimitedAndAmbiguousSlotsBeforeComparison() {
        val members = listOf(1 to "a", 2 to "b", 3 to "c")
        val pins = mapOf(1 to false, 2 to true)
        assertEquals(setOf(a), familyEligible(members, pins) { false })
        assertTrue(familyEligible(members, pins) { it == 1 }.isEmpty())
        assertTrue(familyEligible(members + (1 to null), pins) { false }.isEmpty())
        assertTrue(familyEligible(members + (4 to "a"), pins) { false }.isEmpty())
    }

    @Test fun requiresExplicitConsentAndOnlySharedOverlap() {
        val s = FamilyMatchSession()
        assertFalse(s.publish(scope,a,input(a),eligible,10,false))
        assertTrue(s.publish(scope,b,input(b,setOf(movie,other)),eligible,10,true))
        assertTrue(s.matches(scope,a,input(a),setOf(movie,other),eligible,11).isEmpty())
        assertTrue(s.publish(scope,a,input(a),eligible,10,true))
        assertEquals(listOf(movie),s.matches(scope,a,input(a),setOf(movie,other),eligible,11).map { it.title })
    }
    @Test fun revokeAndExpiryRemovePublication() {
        val s = FamilyMatchSession(); seed(s)
        s.revoke(scope,b)
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,11).isEmpty())
        seed(s)
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,10+FamilyMatchSession.TTL_MS).isEmpty())
    }
    @Test fun accountGenerationAndReusedSlotInvalidate() {
        val s = FamilyMatchSession(); seed(s)
        assertTrue(s.matches(scope,a,input(a),setOf(movie),setOf(a,b.copy(stableId="replacement")),11).isEmpty())
        seed(s)
        assertTrue(s.matches(scope.copy(generation=2),a,input(a),setOf(movie),eligible,11).isEmpty())
        seed(s)
        assertTrue(s.matches(scope.copy(account="other"),a,input(a),setOf(movie),eligible,11).isEmpty())
    }
    @Test fun currentReadCannotExpandConsentAndRestrictionsRemoveParticipants() {
        val s = FamilyMatchSession(); seed(s)
        assertTrue(s.publish(scope,b,input(b,setOf(movie,other)),eligible,10,true))
        assertEquals(listOf(movie),s.matches(scope,a,input(a,setOf(movie,other)),setOf(movie,other),eligible,11).map { it.title })
        assertTrue(s.matches(scope,a,input(a),setOf(movie),setOf(a),11).isEmpty())
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,11).isEmpty())
    }
    @Test fun likedRequiresWatchedAndCannotAlsoBeSaved() {
        val s = FamilyMatchSession()
        for (p in listOf(a,b)) assertTrue(s.publish(scope,p,input(p,setOf(movie),setOf(movie),setOf(movie)),eligible,10,true))
        val match = s.matches(scope,a,input(a,setOf(movie),setOf(movie),setOf(movie)),setOf(movie),eligible,11).single()
        assertTrue(match.savedBy.isEmpty())
        assertEquals(setOf(1,2),match.likedBy)
    }
    @Test fun stampInvalidatesResultsOnRevokeExpiryAndSecurityReset() {
        val s = FamilyMatchSession(); seed(s)
        val initial = s.stamp()
        s.retain(scope,eligible,11)
        assertEquals(initial,s.stamp())
        s.revoke(scope,b)
        assertNotEquals(initial,s.stamp())
        seed(s)
        val renewed = s.stamp()
        s.retain(scope,eligible,10+FamilyMatchSession.TTL_MS)
        assertNotEquals(renewed,s.stamp())
        val expired = s.stamp()
        s.clear()
        assertNotEquals(expired,s.stamp())
    }
    @Test fun ambiguousParticipantsAndOversizedPublicationsRejected() {
        val s = FamilyMatchSession()
        assertFalse(s.publish(scope,a,input(a),setOf(a,a.copy(stableId="duplicate")),10,true))
        val many = (1..FamilyMatchSession.MAX_TITLES+1).map { FamilyTitleKey("tt$it",true) }.toSet()
        seed(s)
        assertFalse(s.publish(scope,a,input(a,many),eligible,10,true))
        assertTrue(s.matches(scope,b,input(b),setOf(movie),eligible,11).isEmpty())
    }
    @Test fun explicitNegativeConsentInvalidatesPriorPublicationAndStamp() {
        val s = FamilyMatchSession()
        seed(s)
        val first = s.stamp()
        assertFalse(s.publish(scope,b,input(b),eligible,11,false))
        assertNotEquals(first,s.stamp())
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,12).isEmpty())
        seed(s)
        assertFalse(s.publish(scope,b,input(b).copy(consent=false),eligible,11,true))
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,12).isEmpty())
        seed(s)
        val before = s.stamp()
        assertTrue(s.matches(scope,b,input(b).copy(consent=false),setOf(movie),eligible,11).isEmpty())
        assertNotEquals(before,s.stamp())
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,12).isEmpty())
    }

    @Test fun ambiguousEligibilityInvalidatesOldPublicationsEvenOnRead() {
        val s = FamilyMatchSession()
        seed(s)
        val first = s.stamp()
        val duplicate = eligible + b.copy(stableId="other")
        assertTrue(s.matches(scope,a,input(a),setOf(movie),duplicate,11).isEmpty())
        assertNotEquals(first,s.stamp())
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,12).isEmpty())
        seed(s)
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible+c.copy(slot=4),11).isEmpty())
        assertTrue(s.matches(scope,a,input(a),setOf(movie),eligible,12).isEmpty())
    }
}
