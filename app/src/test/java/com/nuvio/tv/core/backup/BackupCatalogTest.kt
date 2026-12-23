package com.nuvio.tv.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCatalogTest {
    private fun spec(kind: BackupStoreKind, name: String) = requireNotNull(BackupCatalog.spec(kind, name))

    @Test fun aiCredentialsRemainLocalButGlobalKeysRemainPortable() {
        val local = spec(BackupStoreKind.PROTECTED, "scout_ask_keys")
        val entry = BackupEntry(BackupStoreKind.PROTECTED, local.name, 1, text = "fixture")
        assertNull(BackupCatalog.localExport(BackupPart.SECRETS, entry))
        assertNull(BackupCatalog.partFor(local, "key"))
        assertTrue(!OnlineBackupDocument.includes(local, true))
        assertTrue(!BackupCatalog.newRestoreAllowed(entry))
        assertTrue(PortableKey.available(entry).isEmpty())
        assertTrue(!PortableKey.GEMINI.transferable)
        val global = BackupEntry(BackupStoreKind.PROTECTED, "danplus_tmdb_key", 0, text = "fixture")
        assertEquals(global, BackupCatalog.localExport(BackupPart.SECRETS, global))
        assertTrue(BackupCatalog.newRestoreAllowed(global))
        assertTrue(PortableKey.TMDB.transferable)
    }

    @Test fun localCollectionRevisionAndUndoCannotBeImported() {
        for (name in com.nuvio.tv.data.local.CollectionLocalVersioning.keyNames +
            setOf("special_highlight_profile", "special_highlight_revision", "special_highlight_mutation")) {
            val entry = BackupEntry(BackupStoreKind.PROFILE_STORE, "collections", 1,
                values = mapOf(name to BackupValue.Text("fixture")))
            assertTrue(!BackupCatalog.newRestoreAllowed(entry))
        }
        assertTrue(BackupCatalog.newRestoreAllowed(BackupEntry(BackupStoreKind.PROFILE_STORE, "collections", 1,
            values = mapOf("collections_json" to BackupValue.Text("[]")))))
    }

    @Test fun titleArtworkIsProfileScopedAndPortable() {
        val art = spec(BackupStoreKind.PROFILE_STORE, "title_artwork")
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(art, "movie_42_poster"))
        assertEquals("title_artwork_p3", BackupCatalog.profileStoreFileName(art.name, 3))
    }

    @Test
    fun `debrid keys and add-on links are kept sealed`() {
        val debrid = spec(BackupStoreKind.PROFILE_STORE, "debrid_settings")
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(debrid, "torbox_api_key"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(debrid, "real_debrid_api_key"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(debrid, "preferred_resolver_provider_id"))
        val addons = spec(BackupStoreKind.PROFILE_STORE, "addon_preferences")
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(addons, "installed_addon_urls_ordered"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(addons, "installed_addon_enabled_states"))
    }

    @Test
    fun `box specific sound and picture keys stay apart`() {
        val player = spec(BackupStoreKind.PROFILE_STORE, "player_settings")
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(player, "allow_truehd_passthrough"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(player, "dv7_handling_mode"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(player, "night_mode"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(player, "subtitle_font"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(player, "player_chapters_enabled"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(spec(BackupStoreKind.PROFILE_STORE, "trailer_settings"), "trailer_allow_4k"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(spec(BackupStoreKind.BOX_STORE, "ui_scale_prefs"), "ui_scale"))
    }

    @Test
    fun `cinema backup keeps only the portable intentions`() {
        val cinema = spec(BackupStoreKind.PROFILE_STORE, "cinema_inteligente")
        val portable = mapOf(
            "enabled" to BackupValue.Flag(true),
            "selection_mode" to BackupValue.Text("AUTOMATIC"),
            "quality" to BackupValue.Text("MAXIMUM"),
            "language" to BackupValue.Text("DUBBED"),
            "fallback" to BackupValue.Text("ASK")
        )
        val local = mapOf(
            "limit_to_full_hd" to BackupValue.Flag(true),
            "allow_remux" to BackupValue.Flag(true),
            "future_device_setting" to BackupValue.Flag(true),
            "series_language|tmdb:42" to BackupValue.Text("SUBTITLED"),
            "series_language|tt0000042" to BackupValue.Text("DUBBED"),
            "series_language|https://fixture.invalid/show?token=example" to BackupValue.Text("DUBBED"),
            "series_language|private:42" to BackupValue.Text("DUBBED")
        )
        assertEquals(mapOf(BackupPart.SETTINGS to portable), BackupCatalog.split(cinema, portable + local))
    }

    @Test fun manualCinemaExportContainsOnlyIntentionsEvenForLegacyStoreClassification() {
        val entry = BackupEntry(BackupStoreKind.PROFILE_STORE, "cinema_inteligente", 1, mapOf(
            "enabled" to BackupValue.Flag(true), "language" to BackupValue.Text("DUBBED"),
            "quality" to BackupValue.Text("MAXIMUM"), "fallback" to BackupValue.Text("AUTOMATIC"),
            "selection_mode" to BackupValue.Text("AUTOMATIC"), "allow_remux" to BackupValue.Flag(true)))
        assertEquals(mapOf("enabled" to BackupValue.Flag(true), "language" to BackupValue.Text("DUBBED")),
            BackupCatalog.localExport(BackupPart.SETTINGS, entry)!!.values)
        assertNull(BackupCatalog.localExport(BackupPart.SETTINGS, entry.copy(values = mapOf("quality" to BackupValue.Text("MAXIMUM")))))
        assertNull(BackupCatalog.localExport(BackupPart.DEVICE, entry))
    }

    @Test
    fun `bookkeeping is never copied`() {
        val player = spec(BackupStoreKind.PROFILE_STORE, "player_settings")
        assertNull(BackupCatalog.partFor(player, "migration_max_buffer_bumped_done"))
        assertNull(BackupCatalog.partFor(player, "last_playback_diagnostics_json"))
        assertNull(BackupCatalog.spec(BackupStoreKind.PROFILE_STORE,com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE))
        assertTrue(BackupCatalog.localOnlyStore(com.nuvio.tv.data.local.PLAYBACK_DIAGNOSTICS_FEATURE))
        val profiles = spec(BackupStoreKind.BOX_STORE, "profile_settings")
        assertNull(BackupCatalog.partFor(profiles, "active_profile_id"))
        assertEquals(BackupPart.PROFILES, BackupCatalog.partFor(profiles, "profiles_json"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(profiles, "confirm_exit_enabled"))
    }

    @Test
    fun `stores the account sign-in lives in are not in the catalogue`() {
        val names = BackupCatalog.stores.map { it.name }.toSet()
        listOf("auth_session_notice_store", "profile_settings_sync_state", "member_access", "stream_link_cache",
            "drive_grant", "drive_journal_progress")
            .forEach { assertTrue(it !in names) }
    }

    @Test
    fun `library and watch history go in their own part without sync bookkeeping`() {
        val library = spec(BackupStoreKind.PROFILE_STORE, "library_preferences")
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(library, "library_items"))
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(library, "library_sort_option"))
        assertNull(BackupCatalog.partFor(library, "library_delta_cursor"))
        assertNull(BackupCatalog.partFor(library, "library_delta_initialized"))
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(library, "library_pending_upserts"))
        val pending = spec(BackupStoreKind.PROFILE_STORE, "watch_state_pending_mutations")
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(pending, "progress_upserts"))
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(pending, "watched_deletes"))
        val recent = spec(BackupStoreKind.PROFILE_STORE, "watch_progress_recent_preferences")
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(recent, "watch_progress_map"))
        val state = spec(BackupStoreKind.PROFILE_STORE, "watch_progress_preferences")
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(state, "watch_progress_storage_version"))
        assertNull(BackupCatalog.partFor(state, "watch_progress_delta_cursor"))
        assertNull(BackupCatalog.partFor(state, "last_successful_push_ms"))
        val watched = spec(BackupStoreKind.PROFILE_STORE, "watched_items_preferences")
        assertEquals(BackupPart.HISTORY, BackupCatalog.partFor(watched, "watched_items"))
        assertNull(BackupCatalog.partFor(watched, "watched_items_delta_initialized"))
        assertEquals(
            BackupHistory.stores.toSet(),
            BackupCatalog.stores.filter { it.part == BackupPart.HISTORY }.map { it.name }.toSet()
        )
    }

    @Test
    fun `having seen the first sign-in page comes back with the settings`() {
        val onboarding = spec(BackupStoreKind.BOX_STORE, "app_onboarding")
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(onboarding, "has_seen_auth_qr_on_first_launch"))
    }

    @Test
    fun `profile file names map to profile ids`() {
        assertEquals("layout_settings", BackupCatalog.profileStoreFileName("layout_settings", 1))
        assertEquals("layout_settings_p3", BackupCatalog.profileStoreFileName("layout_settings", 3))
        assertEquals(1, BackupCatalog.profileIdOf("layout_settings", "layout_settings"))
        assertEquals(3, BackupCatalog.profileIdOf("layout_settings", "layout_settings_p3"))
        assertNull(BackupCatalog.profileIdOf("layout_settings", "layout_settings_px"))
    }

    @Test
    fun `split sorts one store into its parts`() {
        val player = spec(BackupStoreKind.PROFILE_STORE, "player_settings")
        val parts = BackupCatalog.split(
            player,
            mapOf(
                "subtitle_font" to BackupValue.Text("inter"),
                "night_mode" to BackupValue.Flag(true),
                "migration_vod_cache_split_done" to BackupValue.Flag(true)
            )
        )
        assertEquals(setOf("subtitle_font"), parts[BackupPart.SETTINGS]?.keys)
        assertEquals(setOf("night_mode"), parts[BackupPart.DEVICE]?.keys)
        assertEquals(2, parts.size)
    }

    @Test fun sourceSelectionIsDeviceScopedWithoutMovingCredentialsOrLanguages() {
        val player = spec(BackupStoreKind.PROFILE_STORE, "player_settings")
        val debrid = spec(BackupStoreKind.PROFILE_STORE, "debrid_settings")
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(player, "stream_auto_play_regex"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(player, "stream_auto_play_selected_addons"))
        assertEquals(BackupPart.DEVICE, BackupCatalog.partFor(debrid, "stream_preferences"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(debrid, "torbox_api_key"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(player, "preferred_audio_language"))
    }
}
