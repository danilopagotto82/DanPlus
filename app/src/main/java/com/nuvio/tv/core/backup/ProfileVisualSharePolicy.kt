package com.nuvio.tv.core.backup

/** Explicit visual groups, not arbitrary settings exports. Poster URLs may carry credentials. */
internal enum class VisualShareGroup(val store: String) {
    FUSION("stream_badge_settings"),
    POSTER("layout_settings")
}

internal object ProfileVisualSharePolicy {
    private val textKeys = setOf("stream_badge_rules", "stream_badge_placement", "player_badge_source")
    private val flagKeys = setOf("show_file_size_badges", "show_addon_logo", "show_badges_in_player")
    private val posterKeys = setOf("custom_poster_url_pattern", "custom_poster_enabled_screens")

    /** Construct a sparse patch, not a replacement snapshot. Missing source values never delete destination values. */
    fun changes(
        group: VisualShareGroup,
        source: Map<String, BackupValue>,
        destination: Map<String, BackupValue>,
        replace: Boolean
    ): Map<String, BackupValue> {
        val keys = when (group) {
            VisualShareGroup.FUSION -> textKeys + flagKeys
            VisualShareGroup.POSTER -> posterKeys
        }
        return source.filter { (key, value) ->
            val previous = destination[key]
            key in keys && valid(key, value) && previous != value &&
                (previous == null || replace && previous::class == value::class)
        }
    }

    private fun valid(key: String, value: BackupValue): Boolean = when (key) {
        in flagKeys -> value is BackupValue.Flag
        "stream_badge_placement" -> value is BackupValue.Text && value.value in setOf("TOP", "BOTTOM")
        "stream_badge_rules", "custom_poster_url_pattern" -> value is BackupValue.Text && value.value.isNotBlank()
        "player_badge_source" -> value is BackupValue.Text
        "custom_poster_enabled_screens" -> value is BackupValue.Text &&
            (value.value.isBlank() || value.value == "none" ||
                value.value.split(',').all { screen -> com.nuvio.tv.core.poster.CustomPosterScreen.entries.any { it.key == screen } })
        else -> false
    }
}
