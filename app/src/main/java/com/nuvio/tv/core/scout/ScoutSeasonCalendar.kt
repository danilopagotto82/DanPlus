package com.nuvio.tv.core.scout

import java.time.LocalDate

/**
 * Shared calendar for existing editorial mixes and future opt-in seasonal visuals.
 * Visual seasons are presentation windows, not claims of official holiday dates.
 * Award ceremonies must use explicitly verified, year-specific dates.
 */
internal object ScoutSeasonCalendar {
    // Public organizer announcements, verified 2026-12-11.
    // This is dated editorial evidence, never an annually repeating rule.
    internal const val awardRevision = "2026-12-11.1"
    internal data class AwardEdition(val code: String, val edition: Int, val start: LocalDate,
        val end: LocalDate, val source: String)
    private val academyDates = "https://press.oscars.org/news/academy-and-abc-announce-show-dates-99th-and-100th-oscarsr"
    private val awards = listOf(
        AwardEdition("oscar", 98, LocalDate.of(2026,3,15), LocalDate.of(2026,3,15),
            "https://press.oscars.org/news/98th-oscarsr-production-team-announced"),
        AwardEdition("oscar", 99, LocalDate.of(2027,3,14), LocalDate.of(2027,3,14), academyDates),
        AwardEdition("oscar", 100, LocalDate.of(2028,3,5), LocalDate.of(2028,3,5), academyDates),
        AwardEdition("cannes", 79, LocalDate.of(2026,5,12), LocalDate.of(2026,5,23),
            "https://www.festival-cannes.com/en/press/press-releases/the-closing-ceremony-of-the-79th-festival-de-cannes/"),
        AwardEdition("cannes", 80, LocalDate.of(2027,5,11), LocalDate.of(2027,5,22),
            "https://www.festival-cannes.com/en/2026/submission-for-films-for-the-2027-official-selection-is-now-open/"),
        AwardEdition("emmy", 78, LocalDate.of(2026,9,14), LocalDate.of(2026,9,14),
            "https://www.televisionacademy.com/awards/rsvp-info-2026"),
        AwardEdition("grande_otelo", 25, LocalDate.of(2026,8,4), LocalDate.of(2026,8,4),
            "https://pgo.academiabrasileiradecinema.com.br/novidades/academia-brasileira-de-cinema-divulga-os-finalistas-do-premio-grande-otelo-2026/")
    )
    internal fun awardEdition(code: String, year: Int): AwardEdition? =
        awards.singleOrNull { it.code == code && it.start.year == year }
    fun window(code: String, year: Int): ClosedRange<LocalDate>? = when (code) {
        "christmas" -> LocalDate.of(year, 12, 1)..LocalDate.of(year + 1, 1, 1)
        "halloween" -> LocalDate.of(year, 10, 1)..LocalDate.of(year, 10, 31)
        "valentines" -> LocalDate.of(year, 2, 1)..LocalDate.of(year, 2, 14)
        "thanksgiving" -> LocalDate.of(year, 11, 1)..LocalDate.of(year, 11, 30)
        "easter" -> scoutEaster(year).let { it.minusDays(21)..it.plusDays(1) }
        "carnival_br" -> scoutEaster(year).minusDays(47).let { it.minusDays(3)..it.plusDays(1) }
        "festa_junina" -> LocalDate.of(year, 6, 1)..LocalDate.of(year, 6, 30)
        "valentines_br" -> LocalDate.of(year, 6, 12)..LocalDate.of(year, 6, 12)
        "new_year" -> LocalDate.of(year, 12, 31)..LocalDate.of(year + 1, 1, 1)
        else -> awardEdition(code, year)?.let { it.start..it.end }
    }

    fun activeYear(code: String, today: LocalDate): Int? =
        sequenceOf(today.year, today.year - 1).firstOrNull { year ->
            window(code, year)?.contains(today) == true
        }

    fun nextStart(code: String, today: LocalDate): LocalDate? {
        val knownAwardStarts = awards.filter { it.code == code }.map { it.start }
        if (knownAwardStarts.isNotEmpty()) return knownAwardStarts.filter { it >= today }.minOrNull()
        val start = window(code, today.year)?.start ?: return null
        return if (start >= today) start else window(code, today.year + 1)?.start
    }

    fun editionYear(code: String, today: LocalDate): Int =
        activeYear(code, today) ?: today.year
}

/** Easter Sunday, by the Gregorian computus. */
internal fun scoutEaster(year: Int): LocalDate {
    val a = year % 19
    val b = year / 100
    val c = year % 100
    val d = b / 4
    val e = b % 4
    val f = (b + 8) / 25
    val g = (b - f + 1) / 3
    val h = (19 * a + b - d - g + 15) % 30
    val i = c / 4
    val k = c % 4
    val l = (32 + 2 * e + 2 * i - h - k) % 7
    val m = (a + 11 * h + 22 * l) / 451
    val month = (h + l - 7 * m + 114) / 31
    val day = (h + l - 7 * m + 114) % 31 + 1
    return LocalDate.of(year, month, day)
}
