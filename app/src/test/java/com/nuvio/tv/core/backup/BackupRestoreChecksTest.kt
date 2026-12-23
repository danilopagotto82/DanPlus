package com.nuvio.tv.core.backup

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRestoreChecksTest {
    @Test fun fileAndOnlineValidatorsUseTheSameGlobalSlotRule() {
        val globals = listOf("danplus_seekr_key", "danplus_tmdb_key", "danplus_wetrakr_client")
        for (name in globals + "scout_ask_keys") {
            val good = if (name in globals) 0 else 1
            val valid = mapOf(BackupPart.SECRETS to listOf(BackupEntry(BackupStoreKind.PROTECTED, name, good, text = "fixture")))
            BackupRestoreChecks.validate(valid, valid.keys)
            BackupRestoreChecks.validateOnline(valid)
            for (bad in listOf(null, -1, if (good == 0) 1 else 0)) {
                val invalid = valid.mapValues { (_, entries) -> entries.map { it.copy(profileId = bad) } }
                assertThrows(BackupFormatException::class.java) { BackupRestoreChecks.validate(invalid, valid.keys) }
                assertThrows(BackupFormatException::class.java) { BackupRestoreChecks.validateOnline(invalid) }
            }
        }
    }
    private fun spec(kind: BackupStoreKind, name: String) = requireNotNull(BackupCatalog.spec(kind, name))

    @Test
    fun `key names found in the review stay sealed`() {
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(spec(BackupStoreKind.PROFILE_STORE, "layout_settings"), "custom_poster_url_pattern"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(spec(BackupStoreKind.PROFILE_STORE, "track_preference"), "sub_addon_url|tt5491994"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(spec(BackupStoreKind.PREFS, "network_dns"), "custom_url"))
        assertEquals(BackupPart.SECRETS, BackupCatalog.partFor(spec(BackupStoreKind.PREFS, "server_configuration"), "publishable_key"))
        assertEquals(BackupPart.SETTINGS, BackupCatalog.partFor(spec(BackupStoreKind.PROFILE_STORE, "layout_settings"), "hero_catalog_key"))
    }

    @Test
    fun `a protected entry with no text is refused before writing`() {
        val entry = BackupEntry(BackupStoreKind.PROTECTED, "media_servers", 1)
        assertThrows(BackupFormatException::class.java) {
            BackupRestoreChecks.validate(mapOf(BackupPart.SECRETS to listOf(entry)), setOf(BackupPart.SECRETS))
        }
    }

    @Test
    fun `online checks accept the validated global Seekr slot and still check profile scoped values`() {
        val entries = mapOf(
            BackupPart.SETTINGS to listOf(cinemaEntry(mapOf("quality" to BackupValue.Text("BALANCED")))),
            BackupPart.SECRETS to listOf(
                BackupEntry(BackupStoreKind.PROTECTED, "danplus_seekr_key", 0, text = "fixture"),
                BackupEntry(BackupStoreKind.PROTECTED, "scout_ask_keys", 2, text = "fixture")
            )
        )
        BackupRestoreChecks.validateOnline(entries)
        BackupRestoreChecks.validate(entries, entries.keys)
        assertThrows(BackupFormatException::class.java) {
            BackupRestoreChecks.validateOnline(entries + (BackupPart.SETTINGS to
                listOf(cinemaEntry(mapOf("quality" to BackupValue.Text("unknown"))))))
        }
    }

    @Test
    fun `a broken profile list is refused, an unchosen part is not looked at`() {
        val entry = BackupEntry(
            BackupStoreKind.BOX_STORE, "profile_settings", values = mapOf("profiles_json" to BackupValue.Text("not json"))
        )
        val entries = mapOf(BackupPart.PROFILES to listOf(entry))
        assertThrows(BackupFormatException::class.java) { BackupRestoreChecks.validate(entries, setOf(BackupPart.PROFILES)) }
        BackupRestoreChecks.validate(entries, setOf(BackupPart.SETTINGS))
    }

    @Test
    fun `a store from a newer version is left for the restore to skip`() {
        val entry = BackupEntry(BackupStoreKind.PREFS, "from_a_later_version")
        BackupRestoreChecks.validate(mapOf(BackupPart.SETTINGS to listOf(entry)), setOf(BackupPart.SETTINGS))
    }

    @Test
    fun `cinema rejects hardware fields malformed values and duplicate slots before writes`() {
        val valid = cinemaEntry(mapOf("quality" to BackupValue.Text("BALANCED")))
        val malformed = listOf(
            valid.copy(values = mapOf("quality" to BackupValue.Flag(true))),
            valid.copy(values = mapOf("enabled" to BackupValue.Text("true"))),
            valid.copy(values = mapOf("fallback" to BackupValue.Text("unknown"))),
            valid.copy(values = valid.values + ("allow_remux" to BackupValue.Flag(true))),
            valid.copy(values = valid.values + ("series_language|tt0000042" to BackupValue.Text("DUBBED"))),
            valid.copy(values = emptyMap())
        )
        val settings = BackupPart.SETTINGS
        BackupRestoreChecks.validate(mapOf(settings to listOf(valid)), setOf(settings))
        (malformed.map { listOf(it) } + listOf(listOf(valid, valid))).forEach {
            assertThrows(BackupFormatException::class.java) {
                BackupRestoreChecks.validate(mapOf(settings to it), setOf(settings))
            }
        }
        assertThrows(BackupFormatException::class.java) {
            BackupRestoreChecks.validate(mapOf(BackupPart.DEVICE to listOf(valid)), setOf(BackupPart.DEVICE))
        }
    }

    @Test
    fun `cinema matches signed in profiles by stable id and rejects unrelated or ambiguous profiles`() {
        val source = """[{"id":1,"serverProfileId":"profile-a"},{"id":2,"serverProfileId":"profile-b"}]"""
        val swapped = """[{"id":1,"serverProfileId":"profile-b"},{"id":2,"serverProfileId":"profile-a"}]"""
        val unrelated = """[{"id":1,"serverProfileId":"profile-c"}]"""
        val ambiguous = """[{"id":1,"serverProfileId":"profile-a"},{"id":2,"serverProfileId":"profile-a"}]"""
        assertEquals(mapOf(1 to 2, 2 to 1), BackupRestoreChecks.cinemaRestoreTargets(source, swapped, signedIn = true))
        assertTrue(BackupRestoreChecks.cinemaRestoreTargets(source, unrelated, signedIn = true).isEmpty())
        assertTrue(BackupRestoreChecks.cinemaRestoreTargets(source, ambiguous, signedIn = true).isEmpty())
        assertTrue(BackupRestoreChecks.cinemaRestoreTargets(null, null, signedIn = true).isEmpty())
    }

    @Test
    fun `cinema local restore uses matching metadata or the implicit sole default profile`() {
        val source = """[{"id":1,"name":"One"},{"id":2,"name":"Two"}]"""
        val other = """[{"id":1,"name":"Other"}]"""
        assertEquals(mapOf(1 to 1, 2 to 2), BackupRestoreChecks.cinemaRestoreTargets(source, source, signedIn = false))
        assertEquals(mapOf(1 to 1), BackupRestoreChecks.cinemaRestoreTargets(null, null, signedIn = false))
        assertTrue(BackupRestoreChecks.cinemaRestoreTargets(source, other, signedIn = false).isEmpty())
        assertTrue(BackupRestoreChecks.cinemaRestoreTargets(source, null, signedIn = false).isEmpty())
    }

    @Test
    fun `reapplying legacy cinema settings preserves local hardware and unspecified intentions`() {
        val enabled = booleanPreferencesKey("enabled")
        val fullHd = booleanPreferencesKey("limit_to_full_hd")
        val remux = booleanPreferencesKey("allow_remux")
        val language = stringPreferencesKey("language")
        val quality = stringPreferencesKey("quality")
        val seriesLanguage = stringPreferencesKey("series_language|tt0000042")
        val prefs = mutablePreferencesOf(
            enabled to false, fullHd to true, remux to false, language to "DUBBED", quality to "BALANCED", seriesLanguage to "DUBBED"
        )
        val spec = spec(BackupStoreKind.PROFILE_STORE, "cinema_inteligente")
        val values = mapOf("quality" to BackupValue.Text("ECONOMY"))
        prefs.replacePart(spec, BackupPart.SETTINGS, values)
        val once = prefs.asMap().toMap()
        prefs.replacePart(spec, BackupPart.SETTINGS, values)
        assertEquals(once, prefs.asMap())
        assertEquals("BALANCED", prefs[quality])
        assertEquals("DUBBED", prefs[language])
        assertEquals("DUBBED", prefs[seriesLanguage])
        assertEquals(false, prefs[enabled])
        assertEquals(true, prefs[fullHd])
        assertEquals(false, prefs[remux])
    }

    @Test
    fun cinemaOptInAndLanguageArePortableButTechnicalSettingsBelongToTheDevice() {
        val common = mapOf("enabled" to BackupValue.Flag(true), "language" to BackupValue.Text("DUBBED"))
        val technical = mapOf("quality" to BackupValue.Text("BALANCED"),
            "selection_mode" to BackupValue.Text("AUTOMATIC"), "allow_remux" to BackupValue.Flag(true))
        val entry = cinemaEntry(common + technical)
        val portable = requireNotNull(OnlineBackupDocument.select(BackupPart.SETTINGS, entry, false))
        assertEquals(common, portable.values)
        assertEquals(technical, DeviceBackupDocument.select(entry, setOf(1))!!.values)
        BackupRestoreChecks.validateOnline(mapOf(BackupPart.SETTINGS to listOf(portable)))

        val profiles = BackupEntry(BackupStoreKind.BOX_STORE, "profile_settings", values = mapOf(
            "profiles_json" to BackupValue.Text("""[{"id":1,"serverProfileId":"viewer","name":"Viewer"}]""")))
        val header = BackupHeader(1234L, "test", BackupDevice("NVIDIA", "Shield", 32),
            listOf("Viewer"), setOf(BackupPart.PROFILES, BackupPart.SETTINGS))
        val entries = mapOf(BackupPart.PROFILES to listOf(profiles), BackupPart.SETTINGS to listOf(entry))
        val encoded = OnlineBackupDocument.encode("owner", header, entries, false)
        val doc = OnlineBackupDocument.decode(encoded, "owner")
        val restored = OnlineBackupDocument.restoreEntries(doc, mapOf(4 to "viewer"))
        val incoming = restored.getValue(BackupPart.SETTINGS).single()
        assertEquals(4, incoming.profileId)
        assertEquals(common, incoming.values)

        // AndroidOnlineRestoreLocal applies only incoming keys, unlike the legacy
        // manual file restorer which replaces an entire part.
        val enabled = booleanPreferencesKey("enabled")
        val remux = booleanPreferencesKey("allow_remux")
        val quality = stringPreferencesKey("quality")
        val selectionMode = stringPreferencesKey("selection_mode")
        val language = stringPreferencesKey("language")
        val prefs = mutablePreferencesOf(enabled to false, remux to false,
            quality to "ECONOMY", selectionMode to "ADVANCED", language to "SUBTITLED")
        incoming.values.forEach { (key, value) -> prefs.putBackupValue(key, value) }
        assertEquals(true, prefs[enabled])
        assertEquals("DUBBED", prefs[language])
        assertEquals("ECONOMY", prefs[quality])
        assertEquals("ADVANCED", prefs[selectionMode])
        assertEquals(false, prefs[remux])
    }

    @Test
    fun legacyManualCinemaRestoreStillPreservesOptInAndSelectionModeWhenAbsent() {
        val cinema = spec(BackupStoreKind.PROFILE_STORE, "cinema_inteligente")
        val enabled = booleanPreferencesKey("enabled")
        val mode = stringPreferencesKey("selection_mode")
        val quality = stringPreferencesKey("quality")
        val remux = booleanPreferencesKey("allow_remux")
        val prefs = mutablePreferencesOf(enabled to true, mode to "AUTOMATIC", quality to "BALANCED", remux to false)
        prefs.replacePart(cinema, BackupPart.SETTINGS, mapOf("quality" to BackupValue.Text("ECONOMY")))
        assertEquals(true, prefs[enabled])
        assertEquals("AUTOMATIC", prefs[mode])
        assertEquals("BALANCED", prefs[quality])
        assertEquals(false, prefs[remux])
    }

    @Test fun manualCinemaOverlayChangesOnlyExplicitPortableFields() {
        val cinema = spec(BackupStoreKind.PROFILE_STORE, "cinema_inteligente")
        val enabled = booleanPreferencesKey("enabled")
        val language = stringPreferencesKey("language")
        val quality = stringPreferencesKey("quality")
        val mode = stringPreferencesKey("selection_mode")
        val prefs = mutablePreferencesOf(enabled to false, language to "SUBTITLED", quality to "ECONOMY", mode to "ADVANCED")
        prefs.replacePart(cinema, BackupPart.SETTINGS, mapOf(
            "enabled" to BackupValue.Flag(true), "language" to BackupValue.Text("DUBBED"),
            "quality" to BackupValue.Text("MAXIMUM"), "selection_mode" to BackupValue.Text("AUTOMATIC")))
        assertEquals(true, prefs[enabled])
        assertEquals("DUBBED", prefs[language])
        assertEquals("ECONOMY", prefs[quality])
        assertEquals("ADVANCED", prefs[mode])
    }

    @Test fun oldOrDifferentCollectionBackupCannotErasePersonalTitles() {
        val personal = """[{"id":"c","folders":[{"id":"f","manualTitles":[{"future":true}]}]}]"""
        val legacy = """[{"id":"c","folders":[{"id":"f"}]}]"""
        val key = stringPreferencesKey("collections_json")
        val collections = spec(BackupStoreKind.PROFILE_STORE, "collections")
        val prefs = mutablePreferencesOf(key to personal)
        val original = prefs.asMap().toMap()
        for (incoming in listOf(emptyMap(), mapOf("collections_json" to BackupValue.Text(legacy)))) {
            assertThrows(BackupFormatException::class.java) { prefs.replacePart(collections, BackupPart.SETTINGS, incoming) }
            assertEquals(original, prefs.asMap())
        }
        prefs.replacePart(collections, BackupPart.SETTINGS, mapOf("collections_json" to BackupValue.Text(personal)))
        assertEquals(original, prefs.asMap())
        assertThrows(BackupFormatException::class.java) {
            requireCollectionBackupCompatible(BackupValue.Text(legacy), BackupValue.Text(personal))
        }
        requireCollectionBackupCompatible(BackupValue.Text(legacy), BackupValue.Text("[]"))
        assertThrows(BackupFormatException::class.java) {
            requireCollectionBackupCompatible(null, BackupValue.Text("not json"))
        }
    }

    @Test fun listFiltersRequireACompatibleCollectionRestoreInBothDirections() {
        val legacy = BackupValue.Text("""[{"id":"c","folders":[{"id":"f"}]}]""")
        val withFilter = BackupValue.Text("""[{"id":"c","folders":[{"id":"f","sourceWatchedFilters":{"v1:list":"WATCHED"}}]}]""")
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(withFilter, legacy) }
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(legacy, withFilter) }
        requireCollectionBackupCompatible(withFilter, withFilter)
    }

    private fun cinemaEntry(values: Map<String, BackupValue>) =
        BackupEntry(BackupStoreKind.PROFILE_STORE, "cinema_inteligente", profileId = 1, values = values)

    @Test
    fun `the viewer is only warned when some items came back and some did not`() {
        assertTrue(BackupRestoreChecks.isPartial(written = 5, failed = 1))
        assertFalse(BackupRestoreChecks.isPartial(written = 5, failed = 0))
        assertFalse(BackupRestoreChecks.isPartial(written = 0, failed = 3))
    }

    @Test
    fun `a file is replaced whole and leaves no part file`() {
        val folder = Files.createTempDirectory("backup").toFile()
        val file = File(folder, "scout/taste_1.json")
        val replace = { source: File, destination: File ->
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            Unit
        }
        BackupRestoreChecks.writeWhole(file, "one", replace)
        BackupRestoreChecks.writeWhole(file, "two", replace)
        assertEquals("two", file.readText())
        assertEquals(listOf(file.name), file.parentFile!!.list()?.toList())
        assertTrue(folder.deleteRecursively())
    }

    @Test
    fun `a failed replacement preserves the earlier backup and removes the partial file`() {
        val folder = Files.createTempDirectory("backup-failed").toFile()
        try {
            val file = File(folder, "previous.json").apply { writeText("previous backup") }
            assertThrows(IOException::class.java) {
                BackupRestoreChecks.writeWhole(file, "new backup") { temp, destination ->
                    assertEquals("new backup", temp.readText())
                    assertEquals("previous backup", destination.readText())
                    throw IOException("Simulated rename failure")
                }
            }
            assertEquals("previous backup", file.readText())
            assertEquals(listOf(file.name), folder.list()?.toList())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `an absurd iteration count in a file is capped, a normal one is kept`() {
        fun document(iterations: Long) = """{"format":"arc-backup","version":1,"header":{},"parts":{},
            "secrets":{"kdf":"PBKDF2WithHmacSHA256","iterations":$iterations,"salt":"a","iv":"b","data":"c"}}"""
        assertEquals(BackupCrypto.MAX_ITERATIONS, BackupFormat.decode(document(2_000_000_000)).sealedSecrets!!.iterations)
        assertEquals(600_000, BackupFormat.decode(document(600_000)).sealedSecrets!!.iterations)
    }
    @Test fun folderOrderRequiresCompatibleRestoreAndPreservesExactRoundTrip() {
        val legacy=BackupValue.Text("""[{"id":"c","folders":[{"id":"f"}]}]""")
        val ordered=BackupValue.Text("""[{"id":"c","folders":[{"id":"f","loadedTitleOrder":"RATING"}]}]""")
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(ordered,legacy) }
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(legacy,ordered) }
        requireCollectionBackupCompatible(ordered,ordered)
    }
    @Test fun themeReferencesRequireCompatibleRestoreInBothDirections() {
        val legacy=BackupValue.Text("""[{"id":"c","folders":[]}]""")
        val linked=BackupValue.Text("""[{"id":"c","folders":[{"id":"f","sources":[{"provider":"scout_theme","scoutThemeId":"theme_time"}]}]}]""")
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(legacy,linked) }
        assertThrows(BackupFormatException::class.java) { requireCollectionBackupCompatible(linked,legacy) }
        requireCollectionBackupCompatible(linked,linked)
    }
}
