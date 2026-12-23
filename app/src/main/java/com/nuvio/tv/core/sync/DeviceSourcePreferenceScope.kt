package com.nuvio.tv.core.sync

/** Source selection is an installation + profile preference, not a cross-device preference. */
internal object DeviceSourcePreferenceScope {
    val playerKeys = setOf(
        "stream_auto_play_mode", "stream_auto_play_source",
        "stream_auto_play_selected_addons", "stream_auto_play_selected_plugins",
        "stream_auto_play_regex", "stream_list_sort",
        "stream_auto_play_prefer_bingegroup_next_episode",
        "stream_auto_play_reuse_binge_group", "stream_auto_play_timeout_seconds",
        "stream_auto_play_eager_ready_enabled", "stream_auto_play_next_episode_fallback_enabled",
        "speculative_stream_search_enabled", "addon_stream_timeout_seconds",
        "plugin_search_timeout_seconds", "preload_next_episode_sources"
    )
    // The existing JSON is one atomic unit: includes the user's release groups and quality rules.
    val debridKeys = setOf("stream_preferences")
    fun keys(feature: String): Set<String> = when (feature) {
        "player_settings" -> playerKeys
        "debrid_settings" -> debridKeys
        else -> emptySet()
    }
}
