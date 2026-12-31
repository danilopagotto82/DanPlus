package com.nuvio.tv.core.scout

import java.time.LocalDate
import com.nuvio.tv.domain.model.ScoutCelebrationMode
import org.junit.Assert.*
import org.junit.Test

class ScoutCelebrationPolicyTest {
    private val automatic = ScoutCelebrationMode.AUTOMATIC
    private val available = setOf("christmas", "new_year", "festa_junina", "valentines_br",
        "carnival_br", "easter", "halloween", "oscar")

    @Test fun automaticSelectsOnlyActiveTheme() {
        assertEquals("christmas", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 12, 22), automatic, available))
        assertEquals("carnival_br", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 2, 17), automatic, available))
        assertEquals("easter", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 4, 5), automatic, available))
        assertNull(ScoutCelebrationPolicy.theme(LocalDate.of(2026, 8, 1), automatic, available))
    }

    @Test fun overlappingWindowsHaveDeterministicPriority() {
        assertEquals("christmas", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 12, 28), automatic, available))
        assertEquals("new_year", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 12, 29), automatic, available))
        assertEquals("new_year", ScoutCelebrationPolicy.theme(LocalDate.of(2027, 1, 4), automatic, available))
        assertNull(ScoutCelebrationPolicy.theme(LocalDate.of(2027, 1, 5), automatic, available))
        assertEquals("valentines_br", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 6, 12), automatic, available))
        assertEquals("festa_junina", ScoutCelebrationPolicy.theme(LocalDate.of(2026, 6, 24), automatic, available))
    }

    @Test fun missingAssetsNeverSelectMissingTheme() {
        val dec25 = LocalDate.of(2026, 12, 25)
        assertEquals("christmas", ScoutCelebrationPolicy.theme(dec25, automatic, setOf("christmas")))
        val dec29 = LocalDate.of(2026, 12, 29)
        assertNull(ScoutCelebrationPolicy.theme(dec29, automatic, setOf("christmas")))
        assertNull(ScoutCelebrationPolicy.theme(dec29, automatic, emptySet()))
        assertNull(ScoutCelebrationPolicy.theme(dec29, automatic, setOf("easter")))
    }

    @Test fun originalAndDisabledNeverSelectCelebration() {
        val date = LocalDate.of(2026, 12, 24)
        assertNull(ScoutCelebrationPolicy.theme(date, ScoutCelebrationMode.ORIGINAL, available))
        assertNull(ScoutCelebrationPolicy.theme(date, ScoutCelebrationMode.DISABLED, available))
    }

    @Test fun unknownOrUnverifiedAwardDatesNeverActivate() {
        assertNull(ScoutCelebrationPolicy.theme(LocalDate.of(2026, 3, 1), automatic, setOf("oscar", "emmy", "unknown")))
    }
    @Test fun explicitPreviewNeverSubstitutesAnotherCelebration() {
        val today = LocalDate.of(2026,12,24)
        assertEquals("christmas", ScoutCelebrationPolicy.previewTheme(today,null,available))
        assertEquals("easter", ScoutCelebrationPolicy.previewTheme(today,"easter",available))
        assertNull(ScoutCelebrationPolicy.previewTheme(today,"emmy",available))
        assertNull(ScoutCelebrationPolicy.previewTheme(today,"christmas",emptySet()))
    }

    @Test fun confirmedAwardRequiresAvailableThemeAndAutomaticMode() {
        val day = LocalDate.of(2027,3,14)
        assertEquals("oscar", ScoutCelebrationPolicy.theme(day, automatic, setOf("oscar")))
        assertNull(ScoutCelebrationPolicy.theme(day, automatic, emptySet()))
        assertNull(ScoutCelebrationPolicy.theme(day, ScoutCelebrationMode.ORIGINAL, setOf("oscar")))
        assertNull(ScoutCelebrationPolicy.theme(day.plusDays(1), automatic, setOf("oscar")))
        assertNull(ScoutCelebrationPolicy.theme(LocalDate.of(2027,9,14), automatic, setOf("emmy")))
    }

}
