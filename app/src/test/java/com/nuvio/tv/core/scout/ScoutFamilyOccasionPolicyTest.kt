package com.nuvio.tv.core.scout

import org.junit.Assert.*
import org.junit.Test

class ScoutFamilyOccasionPolicyTest {
    @Test fun acceptedBrazilianRatings() {
        for (rating in listOf("L", "LIVRE", "10", " livre ")) {
            assertTrue(ScoutFamilyOccasionPolicy.allows(mapOf("BR" to rating)))
        }
    }
    @Test fun rejectsHigherOrUnknownBrazilianRatings() {
        for (rating in listOf("12", "14", "16", "18", "NR", "")) {
            assertFalse(ScoutFamilyOccasionPolicy.allows(mapOf("BR" to rating)))
            assertFalse(ScoutFamilyOccasionPolicy.allows(mapOf("BR" to rating, "US" to "TV-PG")))
        }
    }
    @Test fun requiresRecognizedEvidence() {
        assertFalse(ScoutFamilyOccasionPolicy.allows(emptyMap()))
        assertFalse(ScoutFamilyOccasionPolicy.allows(mapOf("XX" to "18")))
        assertTrue(ScoutFamilyOccasionPolicy.allows(mapOf("XX" to "unknown", "US" to "TV-PG")))
    }
    @Test fun preservesExistingFamilyRules() {
        assertTrue(ScoutFamilyOccasionPolicy.allows(mapOf("US" to "TV-PG", "GB" to "PG")))
        assertFalse(ScoutFamilyOccasionPolicy.allows(mapOf("US" to "TV-MA", "BR" to "L")))
        assertFalse(ScoutFamilyOccasionPolicy.allows(mapOf("US" to "NR")))
    }
}
