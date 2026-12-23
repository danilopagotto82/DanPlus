package com.nuvio.tv.ui.screens.settings

import android.view.KeyEvent
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {

    private fun doc(
        key: Int,
        title: String,
        explanation: String = "",
        keywords: String = "",
        path: String = "",
        altTitle: String = "",
        altExplanation: String = ""
    ) = SettingsSearchDoc(
        key = key,
        title = normalizeSettingsSearchText(title),
        altTitle = normalizeSettingsSearchText(altTitle),
        explanation = normalizeSettingsSearchText(explanation),
        altExplanation = normalizeSettingsSearchText(altExplanation),
        keywords = normalizeSettingsSearchText(keywords),
        path = normalizeSettingsSearchText(path)
    )

    private fun keys(docs: List<SettingsSearchDoc>, query: String) = searchSettings(docs, query).map { it.key }

    @Test
    fun `names come before keywords, explanations and places`() {
        val docs = listOf(
            doc(1, "Calendar reminders", path = "Night owls"),
            doc(2, "Corner message", explanation = "Shows the night before"),
            doc(3, "Volume", keywords = "night"),
            doc(4, "Late night viewing"),
            doc(5, "Night mode")
        )
        assertEquals(listOf(5, 4, 3, 2, 1), keys(docs, "night"))
    }

    @Test
    fun `every word has to be found`() {
        val docs = listOf(doc(1, "Subtitle size"), doc(2, "Subtitle font"))
        assertEquals(listOf(1), keys(docs, "size subtitle"))
        assertEquals(emptyList<Int>(), keys(docs, "subtitle colour"))
    }

    @Test
    fun `a blank search finds nothing`() {
        assertEquals(emptyList<Int>(), keys(listOf(doc(1, "Night mode")), "   "))
    }

    @Test
    fun `accents and case do not matter`() {
        assertEquals(listOf(1), keys(listOf(doc(1, "Sous-titres préférés")), "PREFERES"))
        assertEquals(listOf(1), keys(listOf(doc(1, "Größe")), "grosse"))
        assertEquals(listOf(1), keys(listOf(doc(1, "Altyazı dili")), "altyazi"))
    }

    @Test
    fun `arabic letter forms are treated as one`() {
        assertEquals(listOf(1), keys(listOf(doc(1, "الإعدادات المتقدمة")), "الاعدادات"))
        assertEquals(listOf(1), keys(listOf(doc(1, "الترجمة")), "الترجمه"))
    }

    @Test
    fun `languages without spaces match inside the text`() {
        assertEquals(listOf(1), keys(listOf(doc(1, "字幕の設定")), "設定"))
    }

    @Test
    fun `japanese voiced marks stay different`() {
        assertEquals(emptyList<Int>(), keys(listOf(doc(1, "テスト")), "デスト"))
    }

    @Test
    fun `english still finds a translated setting`() {
        val docs = listOf(doc(1, "Nachtmodus", altTitle = "Night mode", altExplanation = "Lifts quiet moments"))
        assertEquals(listOf(1), keys(docs, "night"))
        assertEquals(listOf(1), keys(docs, "quiet"))
    }

    @Test
    fun `format placeholders are not searchable`() {
        assertEquals(emptyList<Int>(), keys(listOf(doc(1, "%1\$s selected")), "s selected x"))
        assertEquals("selected", normalizeSettingsSearchText("%1\$s selected"))
    }

    @Test
    fun `modes decide what can be reached`() {
        val entry = SettingsSearchEntry(0, 0, SettingsCategory.PLAYBACK, modes = SettingsSearchModes.ADVANCED)
        assertFalse(entry.availableIn(isEssentialMode = true))
        assertTrue(entry.availableIn(isEssentialMode = false))
        val essential = entry.copy(modes = SettingsSearchModes.ESSENTIAL)
        assertTrue(essential.availableIn(isEssentialMode = true))
        assertFalse(essential.availableIn(isEssentialMode = false))
    }

    @Test
    fun `each interface finds only its own rows`() {
        val both = SettingsSearchEntry(0, 0, SettingsCategory.APPEARANCE)
        val original = both.copy(look = SettingsSearchLook.ORIGINAL)
        val v2 = both.copy(look = SettingsSearchLook.V2)
        assertTrue(both.shownIn(isV2 = true) && both.shownIn(isV2 = false))
        assertTrue(original.shownIn(isV2 = false))
        assertFalse(original.shownIn(isV2 = true))
        assertTrue(v2.shownIn(isV2 = true))
        assertFalse(v2.shownIn(isV2 = false))
    }

    @Test
    fun `remote down leaves the search box for the results`() {
        assertTrue(leavesSearchFieldDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, hasResults = true))
    }

    @Test
    fun `remote down stays in the search box without results`() {
        assertFalse(leavesSearchFieldDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_DOWN, hasResults = false))
    }

    @Test
    fun `only the press of down moves, not the release or other keys`() {
        assertFalse(leavesSearchFieldDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.ACTION_UP, hasResults = true))
        assertFalse(leavesSearchFieldDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN, hasResults = true))
        assertFalse(leavesSearchFieldDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN, hasResults = true))
        assertFalse(leavesSearchFieldDown(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, hasResults = true))
    }

    @Test
    fun `a page leaves focus alone while a search result is landing`() {
        val jump = SettingsJumpState()
        assertFalse(jump.busy)
        jump.start(SettingsSearchEntry(0, 0, SettingsCategory.APPEARANCE), "App language")
        assertTrue(jump.busy)
        jump.land()
        assertTrue(jump.busy)
        jump.clearLanded()
        assertFalse(jump.busy)
    }

    @Test
    fun `a jump that gives up lets the page take focus again`() {
        val jump = SettingsJumpState()
        jump.start(SettingsSearchEntry(0, 0, SettingsCategory.APPEARANCE), "App language")
        jump.giveUp()
        assertFalse(jump.busy)
    }

    private val settingsFolder = File(
        listOf(File("src/main"), File("app/src/main")).first { it.isDirectory },
        "java/com/nuvio/tv/ui/screens/settings"
    )

    private val pagesWithoutSearch = setOf(
        "AppIconPicker.kt", "DebugSettingsScreen.kt", "DeviceAssessmentScreen.kt", "FloppyAccountDialog.kt",
        "FormatCheckScreen.kt", "MdbListLibraryListsDialog.kt", "MediaServerSettingsScreen.kt",
        "MediaServersSettingsScreen.kt", "PlexSignInDialog.kt", "SettingsDesignSystem.kt",
        "SettingsSectionComponents.kt", "SiloSignInDialog.kt", "TrackingProviderDialogs.kt"
    )

    @Test
    fun onlineBackupEntriesRespectBuildFlag() {
        val online = SETTINGS_SEARCH_ENTRIES.filter {
            it.title == R.string.backup_online_save || it.title == R.string.backup_online_restore
        }
        assertEquals(if (BuildConfig.DANPLUS_ONLINE_BACKUP) 2 else 0, online.size)
        assertTrue(online.all { it.category == SettingsCategory.BACKUP })
    }

    private val rowsWithoutSearch = setOf("experience_mode_switch_to_advanced")

    // These are not independently reachable settings. They require an already-open
    // dialog/draft, or the standalone assessment flow (DeviceAssessmentScreen).
    // Keep exemptions exact by file and resource, never omit an entire feature.
    private val contextualRowsWithoutSearch = setOf(
        "assessment_audio_connection" to "AssessmentAudioInstallationRows.kt",
        "family_match_revoke" to "FamilyMatchViewModel.kt",
        "personal_history_previous" to "FamilyMatchViewModel.kt",
        "personal_history_next" to "FamilyMatchViewModel.kt",
        "personal_history_previous" to "PersonalHistoryViewModel.kt",
        "personal_history_next" to "PersonalHistoryViewModel.kt",
        "personal_recovery_confirm" to "ProfileSettingsContent.kt",
        "personal_recovery_save" to "ProfileSettingsContent.kt",
        "personal_recovery_restore" to "ProfileSettingsContent.kt",
        "personal_recovery_confirm" to "PersonalHistoryViewModel.kt",
        "personal_recovery_save" to "PersonalHistoryViewModel.kt",
        "personal_recovery_restore" to "PersonalHistoryViewModel.kt",
        "scout_mosaic_save" to "ScoutSettingsContent.kt",
        "scout_mosaic_reset" to "ScoutSettingsContent.kt"
    )

    @Test
    fun `every settings row with a fixed name can be found`() {
        val index = File(settingsFolder, "SettingsSearchIndex.kt").readText()
        val row = Regex("""(?:Settings(?:Toggle|Action)Row|V2ChoiceRow)\(\s*title = stringResource\(R\.string\.(\w+)\)\s*,""")
        val fixedRows = settingsFolder.listFiles().orEmpty()
            .filter { it.extension == "kt" && it.name !in pagesWithoutSearch }
            .flatMap { file -> row.findAll(file.readText()).map { it.groupValues[1] to file.name }.toList() }
        assertTrue("Remove stale contextual exemptions", fixedRows.containsAll(contextualRowsWithoutSearch))
        assertTrue("Never index internal mutation or paging commands",
            contextualRowsWithoutSearch.none { (name, _) -> "R.string.$name," in index })
        val recovery = File(settingsFolder, "PersonalHistoryViewModel.kt").readText()
        val replayDialog = recovery.substringAfter("state.replayMode -> {").substringBefore("if (state.recoveryAction != null)")
        assertTrue("Recovery commands must remain in the replay dialog", "when (state.recoveryAction)" in replayDialog &&
            "ReplayRecoveryAction.SAVE ->" in replayDialog && "ReplayRecoveryAction.RESTORE ->" in replayDialog &&
            "R.string.personal_recovery_confirm" in replayDialog &&
            "R.string.personal_recovery_save" in replayDialog && "R.string.personal_recovery_restore" in replayDialog)
        val youtube = File(settingsFolder, "OfficialTrailerCredentialSettings.kt").readText()
        // The contextual action is inside the management dialogs, never a standalone row.
        assertFalse(fixedRows.any { it.first == "official_youtube_test_connection" })
        assertTrue("Central YouTube probe must require enabled consent and no active request",
            Regex("""if \(manage && !confirm\) NuvioDialog\([\s\S]*?SettingsDialogActionButton\(text = stringResource\(R\.string\.official_youtube_test_connection\),\s*enabled = enabled == true && !busy""").containsMatchIn(youtube))
        assertTrue("Local test must live in the management dialog, with no active request",
            Regex("""if \(manageYoutube\) NuvioDialog\([\s\S]*?SettingsDialogActionButton\(text = stringResource\(R\.string\.official_youtube_test_connection\),\s*enabled = job == null && !testingConnection""").containsMatchIn(youtube))
        val runtime = File(settingsFolder.parentFile.parentFile.parentFile,
            "data/trailer/OfficialTrailerAndroidAccess.kt").readText()
        assertTrue("Manual recovery must recheck the actual binding and central consent",
            "val target = accessBinding() ?: return ConnectionStatus.NOT_CONFIGURED" in runtime &&
                "if (!centralConsent(target)) return@withLock false" in runtime &&
                "OfficialTrailerQuota.reserve(context, request)" in runtime &&
                "source.value === issued && target == accessBinding()" in runtime)
        assertTrue("YouTube settings page remains searchable",
            "SettingsSearchEntry(R.string.official_trailer_credentials," in index &&
                "testar conexao" in index && "test connection" in index)
        val family = File(settingsFolder, "FamilyMatchViewModel.kt").readText()
        assertTrue("Verify the conditional contextual family action",
            "title = stringResource(if (state.preference?.enabled == true) R.string.family_match_compare else R.string.family_match_publish)" in family)
        assertTrue("Never index conditional family mutations",
            listOf("family_match_compare", "family_match_publish").none { "R.string.$it," in index })
        val tracking = File(settingsFolder, "TrackingSettingsScreen.kt").readText()
        val simklDisabled = !com.nuvio.tv.data.simkl.SIMKL_RELEASE_ENABLED
        assertTrue("SIMKL row must remain behind the release guard",
            Regex("""if \(simklEnabled\) \{\s*SettingsActionRow\(\s*title = stringResource\(R\.string\.simkl_name\)""").containsMatchIn(tracking))
        assertTrue("SIMKL overview default follows the release guard",
            "simklEnabled: Boolean = SIMKL_RELEASE_ENABLED" in tracking)
        if (simklDisabled) assertTrue("Disabled SIMKL must not appear in search",
            SETTINGS_SEARCH_ENTRIES.none { it.title == R.string.simkl_name })
        val missing = fixedRows.filter { (name, file) ->
            !(simklDisabled && name == "simkl_name" && file == "TrackingSettingsScreen.kt") &&
                name !in rowsWithoutSearch && (name to file) !in contextualRowsWithoutSearch &&
                "R.string.$name," !in index
        }
        assertEquals("Add these rows to SettingsSearchIndex.kt", emptyList<Pair<String, String>>(), missing)
    }

    @Test
    fun `every entry still points at a row`() {
        val index = File(settingsFolder, "SettingsSearchIndex.kt").readText()
        val pages = settingsFolder.listFiles().orEmpty()
            .filter { it.extension == "kt" && it.name != "SettingsSearchIndex.kt" }
            .joinToString("\n") { it.readText() }
        val gone = Regex("""SettingsSearchEntry\(R\.string\.(\w+),""").findAll(index)
            .map { it.groupValues[1] }
            .filter { "R.string.$it" !in pages }
            .toList()
        assertEquals(emptyList<String>(), gone)
    }
    @Test
    fun danplusSearchEntriesRespectFeatureAndProfileGates() {
        val entries = SETTINGS_SEARCH_ENTRIES
        val titles = entries.map { it.title }
        assertTrue(R.string.danplus_ambient_trailers in titles)
        assertTrue(R.string.danplus_ambient_volume in titles)
        assertTrue(R.string.personal_history_title in titles)
        assertTrue(R.string.personal_replay_title in titles)
        assertTrue(R.string.layout_show_library_badge in titles)
        assertEquals(BuildConfig.SIGNATURE_LAB, R.string.settings_p2p_ram_preference_title in titles)
        assertEquals(com.nuvio.tv.data.simkl.SIMKL_RELEASE_ENABLED, R.string.simkl_name in titles)
        assertEquals(com.nuvio.tv.core.scout.FAMILY_MATCH_HOMOLOGATED, R.string.family_match_title in titles)
        assertEquals(com.nuvio.tv.core.player.CINEMA_AUTOMATIC_HOMOLOGATED, R.string.cinema_delivery_learning in titles)
        val personal = com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED
        assertEquals(personal, R.string.danplus_org_title in titles)
        assertEquals(!personal, R.string.scout_mosaic_edit in titles)
        val secondary = visibleSettingsCategories(false,false,false)
        assertTrue(entries.filter { it.category in secondary }.none {
            it.title == R.string.personal_history_title || it.title == R.string.personal_replay_title || it.title == R.string.family_match_title
        })
        for (id in listOf(R.string.danplus_celebrations_mode,R.string.danplus_celebrations_preview_choose)) {
            val entry = entries.single { it.title == id }
            assertTrue(entry.shownIn(true))
            assertFalse(entry.shownIn(false))
        }
        assertTrue(entries.none { it.title in setOf(R.string.family_match_publish,R.string.family_match_revoke,
            R.string.personal_history_previous,R.string.personal_history_next,R.string.scout_mosaic_save,R.string.scout_mosaic_reset) })
    }
}
