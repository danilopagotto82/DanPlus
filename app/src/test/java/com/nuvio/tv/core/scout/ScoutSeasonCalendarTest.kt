package com.nuvio.tv.core.scout

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ScoutSeasonCalendarTest {
    @Test fun christmasKeepsEditionAcrossNewYear() {
        assertEquals(2026, ScoutSeasonCalendar.editionYear("christmas", LocalDate.of(2026, 12, 31)))
        assertEquals(2026, ScoutSeasonCalendar.editionYear("christmas", LocalDate.of(2027, 1, 1)))
        assertNull(ScoutSeasonCalendar.activeYear("christmas", LocalDate.of(2027, 1, 2)))
    }

    @Test fun easterUsesExistingComputus() {
        assertEquals(LocalDate.of(2026, 3, 15), ScoutSeasonCalendar.window("easter", 2026)?.start)
        assertEquals(LocalDate.of(2027, 3, 29), ScoutSeasonCalendar.window("easter", 2027)?.endInclusive)
    }

    @Test fun brazilianCalendarDoesNotChangeLegacyEditorialWindows() {
        assertEquals(LocalDate.of(2026, 2, 14), ScoutSeasonCalendar.window("carnival_br", 2026)?.start)
        assertEquals(LocalDate.of(2026, 2, 18), ScoutSeasonCalendar.window("carnival_br", 2026)?.endInclusive)
        assertEquals(LocalDate.of(2026, 6, 12), ScoutSeasonCalendar.window("valentines_br", 2026)?.start)
        assertEquals(LocalDate.of(2026, 2, 14), ScoutSeasonCalendar.window("valentines", 2026)?.endInclusive)
        assertEquals(LocalDate.of(2026, 6, 30), ScoutSeasonCalendar.window("festa_junina", 2026)?.endInclusive)
    }

    @Test fun noInventedAwardDates() {
        assertNull(ScoutSeasonCalendar.window("oscar", 2029))
        assertNull(ScoutSeasonCalendar.window("emmy", 2027))
        assertNull(ScoutSeasonCalendar.window("grande_otelo", 2027))
        assertNull(ScoutSeasonCalendar.window("cannes", 2028))
        assertNull(ScoutSeasonCalendar.nextStart("unknown", LocalDate.of(2026, 12, 2)))
    }

    @Test fun nextStartPreservesExistingBehavior() {
        assertEquals(LocalDate.of(2026, 12, 1), ScoutSeasonCalendar.nextStart("christmas", LocalDate.of(2026, 11, 12)))
        assertEquals(LocalDate.of(2027, 10, 1), ScoutSeasonCalendar.nextStart("halloween", LocalDate.of(2026, 11, 12)))
    }

    @Test fun confirmedAwardEditionsAreYearSpecificAndSourced() {
        val oscar = requireNotNull(ScoutSeasonCalendar.awardEdition("oscar", 2027))
        assertEquals(99, oscar.edition)
        assertEquals(LocalDate.of(2027, 3, 14), oscar.start)
        assertEquals(oscar.start, oscar.end)
        assertTrue(oscar.source.startsWith("https://press.oscars.org/"))
        assertEquals(LocalDate.of(2028,3,5), ScoutSeasonCalendar.nextStart("oscar", LocalDate.of(2027,3,15)))
        assertNull(ScoutSeasonCalendar.nextStart("oscar", LocalDate.of(2028,3,6)))
        assertEquals(LocalDate.of(2026,8,4), ScoutSeasonCalendar.window("grande_otelo",2026)?.start)
        assertEquals(LocalDate.of(2026,9,14), ScoutSeasonCalendar.window("emmy",2026)?.start)
    }
    @Test fun festivalRangeDoesNotBecomeRecurringDate() {
        assertEquals(2027, ScoutSeasonCalendar.activeYear("cannes",LocalDate.of(2027,5,11)))
        assertEquals(2027, ScoutSeasonCalendar.activeYear("cannes",LocalDate.of(2027,5,22)))
        assertNull(ScoutSeasonCalendar.activeYear("cannes",LocalDate.of(2027,5,23)))
        assertNull(ScoutSeasonCalendar.nextStart("cannes",LocalDate.of(2027,5,23)))
    }

    @Test fun brazilianVisualCalendarHasZeroOverlapAndAutoRollsOnDec31() {
        val themes = listOf("carnival_br", "easter", "valentines_br", "festa_junina", "halloween", "christmas", "new_year")
        // Verify Dec 31 automatically prepares next year's Brazilian calendar (2027) with +/- 3 days window
        val rolled = ScoutSeasonCalendar.syncBrazilianCalendarFor(LocalDate.of(2026, 12, 31))
        assertEquals(2027, rolled.year)
        assertEquals(LocalDate.of(2027, 2, 6)..LocalDate.of(2027, 2, 12), rolled.windows["carnival_br"])
        assertEquals(LocalDate.of(2027, 3, 25)..LocalDate.of(2027, 3, 31), rolled.windows["easter"])
        assertEquals(LocalDate.of(2027, 6, 9)..LocalDate.of(2027, 6, 15), rolled.windows["valentines_br"])
        assertEquals(LocalDate.of(2027, 6, 21)..LocalDate.of(2027, 6, 27), rolled.windows["festa_junina"])
        assertEquals(LocalDate.of(2027, 10, 28)..LocalDate.of(2027, 11, 3), rolled.windows["halloween"])
        assertEquals(LocalDate.of(2027, 12, 22)..LocalDate.of(2027, 12, 28), rolled.windows["christmas"])
        assertEquals(LocalDate.of(2027, 12, 29)..LocalDate.of(2028, 1, 4), rolled.windows["new_year"])

        // Verify zero overlap across every single day of 2026, 2027 and 2028
        for (year in listOf(2026, 2027, 2028)) {
            var day = LocalDate.of(year, 1, 1)
            val end = LocalDate.of(year, 12, 31)
            while (!day.isAfter(end)) {
                val active = themes.filter { ScoutSeasonCalendar.visualActiveYear(it, day) != null }
                assertTrue("Overlap on $day: $active", active.size <= 1)
                day = day.plusDays(1)
            }
        }
    }

}

