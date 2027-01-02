package com.nuvio.tv.core.scout

import java.time.LocalDate
import com.nuvio.tv.domain.model.ScoutCelebrationMode

/**
 * Presentation policy only. Does not change editorial mixes, intro preferences,
 * audio, playback, profile state or the renderer. A theme is eligible only
 * when its local assets are available; unknown dates keep the original look.
 */


internal object ScoutCelebrationPolicy {
    // Narrow, date-specific events win over longer presentation windows.
    // Only explicitly dated editions with existing available visual assets qualify.
    private val priority = listOf(
        "oscar", "emmy", "grande_otelo", "cannes",
        "new_year", "valentines_br", "carnival_br", "easter",
        "christmas", "festa_junina", "halloween"
    )

    fun theme(
        today: LocalDate,
        mode: ScoutCelebrationMode,
        availableThemes: Set<String>
    ): String? {
        if (mode != ScoutCelebrationMode.AUTOMATIC) return null
        return priority.firstOrNull {
            it in availableThemes && ScoutSeasonCalendar.visualActiveYear(it, today) != null
        }
    }
    /** An explicit unavailable preview must never be replaced by a different event. */
    fun previewTheme(today: LocalDate, requested: String?, availableThemes: Set<String>): String? =
        if (requested == null) theme(today, ScoutCelebrationMode.AUTOMATIC, availableThemes)
        else requested.takeIf { it in availableThemes }

}
