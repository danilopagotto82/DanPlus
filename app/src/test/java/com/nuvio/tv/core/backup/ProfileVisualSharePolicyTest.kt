package com.nuvio.tv.core.backup

import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.ui.screens.profile.shareSelectionReady
import com.nuvio.tv.ui.screens.profile.profileTransferCanSend
import org.junit.Assert.*
import org.junit.Test

class ProfileVisualSharePolicyTest {
    @Test fun transferHubPreservesAuthenticatedRecipientEligibility() {
        val source = UserProfile(1, "A", "#000000", serverProfileId = "a")
        val target = UserProfile(2, "B", "#000000", serverProfileId = "b")
        val local = target.copy(serverProfileId = null)
        assertTrue(profileTransferCanSend(source, listOf(source, target), true))
        assertFalse(profileTransferCanSend(source, listOf(source, target), false))
        assertFalse(profileTransferCanSend(source, listOf(source, local), true))
        assertFalse(profileTransferCanSend(source, listOf(source), true))
        assertFalse(profileTransferCanSend(source, listOf(target), true))
        assertFalse(profileTransferCanSend(source, listOf(source.copy(serverProfileId = "changed"), target), true))
        assertFalse(profileTransferCanSend(source.copy(serverProfileId = null), listOf(source, target), true))
    }

    @Test fun sharingAndReplacementRequireCurrentRecipientsExplicitChoicesAndIdleState() {
        val source = UserProfile(1, "A", "#000000", serverProfileId = "a")
        val target = UserProfile(2, "B", "#000000", serverProfileId = "b")
        val profiles = listOf(source, target)
        val selection = setOf(target)
        val visual = setOf(VisualShareGroup.FUSION)
        assertTrue(shareSelectionReady(source, profiles, selection, emptySet(), visual, false))
        assertFalse(shareSelectionReady(source, profiles, selection, emptySet(), visual, true))
        assertFalse(shareSelectionReady(source, profiles, selection, emptySet(), emptySet(), false))
        assertFalse(shareSelectionReady(source, profiles, emptySet(), emptySet(), visual, false))
        assertFalse(shareSelectionReady(source, profiles, setOf(source), emptySet(), visual, false))
        assertFalse(shareSelectionReady(source, listOf(target), selection, emptySet(), visual, false))
        val replaced = listOf(source, target.copy(serverProfileId = "other"))
        assertFalse(shareSelectionReady(source, replaced, selection, emptySet(), visual, false))
    }

    @Test fun fusionCopiesOnlyExplicitVisualFields() {
        val source = mapOf("stream_badge_rules" to BackupValue.Text("rules"),
            "show_addon_logo" to BackupValue.Flag(false), "trakt_token" to BackupValue.Text("private"),
            "custom_poster_url_pattern" to BackupValue.Text("poster"))
        assertEquals(source.filterKeys { it in setOf("stream_badge_rules", "show_addon_logo") },
            ProfileVisualSharePolicy.changes(VisualShareGroup.FUSION, source, emptyMap(), false))
    }
    @Test fun posterSelectionDoesNotCopyLayoutOrKeys() {
        val source = mapOf("custom_poster_url_pattern" to BackupValue.Text("pattern"),
            "custom_poster_enabled_screens" to BackupValue.Text("home,collections"),
            "poster_size" to BackupValue.Whole(4), "tmdb_api_key" to BackupValue.Text("private"))
        assertEquals(source.filterKeys { it.startsWith("custom_poster_") },
            ProfileVisualSharePolicy.changes(VisualShareGroup.POSTER, source, emptyMap(), true))
    }
    @Test fun replaceIsExplicitAndMissingSourceDoesNotClearDestination() {
        val source = mapOf("stream_badge_placement" to BackupValue.Text("TOP"))
        val dest = mapOf("stream_badge_placement" to BackupValue.Text("BOTTOM"), "show_addon_logo" to BackupValue.Flag(true))
        assertTrue(ProfileVisualSharePolicy.changes(VisualShareGroup.FUSION, source, dest, false).isEmpty())
        assertEquals(source, ProfileVisualSharePolicy.changes(VisualShareGroup.FUSION, source, dest, true))
    }
    @Test fun rejectsWrongTypesAndUnknownScreen() {
        val source = mapOf("show_addon_logo" to BackupValue.Text("false"), "stream_badge_placement" to BackupValue.Text("UNKNOWN"))
        assertTrue(ProfileVisualSharePolicy.changes(VisualShareGroup.FUSION, source, emptyMap(), true).isEmpty())
        assertTrue(ProfileVisualSharePolicy.changes(VisualShareGroup.POSTER,
            mapOf("custom_poster_enabled_screens" to BackupValue.Text("unknown")), emptyMap(), true).isEmpty())
    }
    @Test fun unchangedOrMismatchedDestinationTypeNotOverwritten() {
        val source = mapOf("show_addon_logo" to BackupValue.Flag(false), "show_badges_in_player" to BackupValue.Flag(false))
        val dest = mapOf("show_addon_logo" to BackupValue.Flag(false), "show_badges_in_player" to BackupValue.Text("bad"))
        assertTrue(ProfileVisualSharePolicy.changes(VisualShareGroup.FUSION, source, dest, true).isEmpty())
    }
}
