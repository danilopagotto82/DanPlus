package com.nuvio.tv.core.backup

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class DeviceBackupDocumentTest {
    private val shield=DeviceBackupIdentity(UUID.randomUUID().toString(),"Shield Sala",BackupDevice("NVIDIA","Shield",32))
    private val shield2=DeviceBackupIdentity(UUID.randomUUID().toString(),"Shield Quarto",shield.device)
    private val fire=DeviceBackupIdentity(UUID.randomUUID().toString(),"Fire",BackupDevice("Amazon","Fire",32))
    private val owner="fixture-owner"
    private val player=BackupEntry(BackupStoreKind.PROFILE_STORE,"player_settings",1,
        mapOf("stream_auto_play_regex" to BackupValue.Text("REMUX")))
    private val box=BackupEntry(BackupStoreKind.BOX_STORE,"device_local_player_prefs", values=mapOf(
        "assessment_include_sources_1" to BackupValue.Flag(true),
        "assessment_installation_v1" to BackupValue.Text("local")))
    private val snapshot=DeviceBackupSnapshot(owner,shield,mapOf(1 to "remote-a"),listOf(player,box))
    @Test fun roundTripAndOwnerBinding() {
        val raw=DeviceBackupDocument.encode(snapshot)
        assertEquals(snapshot,DeviceBackupDocument.decode(raw,owner,shield.installation))
        assertTrue(runCatching { DeviceBackupDocument.decode(raw,"other",shield.installation) }.isFailure)
        assertTrue(runCatching { DeviceBackupDocument.decode(raw,owner,shield2.installation) }.isFailure)
    }
    @Test fun sameModelRequiresExplicitChoiceAndRemapsProfile() {
        val target=DeviceBackupDocument.restoreEntries(snapshot,shield2,mapOf(4 to "remote-a"),setOf("remote-a"))
        assertEquals(4,target.first().profileId)
        assertEquals(mapOf("assessment_include_sources_4" to BackupValue.Flag(true)),target.last().values)
        assertTrue(runCatching { DeviceBackupDocument.restoreEntries(snapshot,fire,mapOf(4 to "remote-a"),setOf("remote-a")) }.isFailure)
    }
    @Test fun audioRouteSettingsStayOnOriginalInstallation() {
        val route = player.copy(values = player.values + ("allow_truehd_passthrough" to BackupValue.Flag(true)))
        val source = snapshot.copy(entries = listOf(route))
        val same = DeviceBackupDocument.restoreEntries(source, shield, mapOf(1 to "remote-a"), setOf("remote-a"))
        assertEquals(route, same.single())
        val other = DeviceBackupDocument.restoreEntries(source, shield2, mapOf(4 to "remote-a"), setOf("remote-a"))
        assertEquals(player.copy(profileId = 4), other.single())
    }
    @Test fun cinemaTechnicalSettingsRestoreOnlyToOriginalInstallationAndStableProfile() {
        val cinema = BackupEntry(BackupStoreKind.PROFILE_STORE, "cinema_inteligente", 1, mapOf(
            "quality" to BackupValue.Text("MAXIMUM"), "fallback" to BackupValue.Text("ASK"),
            "selection_mode" to BackupValue.Text("AUTOMATIC"), "allow_remux" to BackupValue.Flag(true),
            "limit_to_full_hd" to BackupValue.Flag(false)))
        val source = snapshot.copy(entries = listOf(cinema, player))
        val decoded = DeviceBackupDocument.decode(DeviceBackupDocument.encode(source), owner, shield.installation)
        assertEquals(source, decoded)
        assertEquals(listOf(cinema.copy(profileId = 4), player.copy(profileId = 4)),
            DeviceBackupDocument.restoreEntries(decoded, shield, mapOf(4 to "remote-a"), setOf("remote-a")))
        assertEquals(listOf(player.copy(profileId = 4)),
            DeviceBackupDocument.restoreEntries(decoded, shield2, mapOf(4 to "remote-a"), setOf("remote-a")))
    }
    @Test fun excludesSecretsAndPortableHistory() {
        val bad=player.copy(values=player.values+("token" to BackupValue.Text("fixture")))
        assertEquals(player,DeviceBackupDocument.select(bad,setOf(1)))
        assertTrue(runCatching { DeviceBackupDocument.encode(snapshot.copy(entries=listOf(bad))) }.isFailure)
        assertNull(DeviceBackupDocument.select(BackupEntry(BackupStoreKind.PROFILE_STORE,"addon_preferences",1,
            mapOf("installed_addon_urls" to BackupValue.Texts(setOf("fixture")))),setOf(1)))
    }
}
