package com.nuvio.tv.core.backup

import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.json.JSONObject

class OnlineBackupDocumentTest {
    private val owner = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val pin = "942681035724"
    private val seekrKey = "sk_live_" + "a".repeat(64)
    private val header = BackupHeader(1234L, "test", BackupDevice("", "", 0), listOf("Dan", "Other"), emptySet())
    private val input = mapOf(
        BackupPart.PROFILES to listOf(
            BackupEntry(BackupStoreKind.BOX_STORE, "profile_settings", values = mapOf(
                "profiles_json" to BackupValue.Text("""[{"id":1,"serverProfileId":"dan","avatarUrl":"private-avatar-fixture"},{"id":2,"serverProfileId":"other"}]""")
            )),
            BackupEntry(BackupStoreKind.PREFS, "profile_local_avatars", values = mapOf("p1" to BackupValue.Text("fun:animals/fox")))
        ),
        BackupPart.SETTINGS to listOf(
            preference(CINEMA_SETTINGS_STORE, 1, "quality" to "MAXIMUM", "language" to "DUBBED"),
            preference("player_settings", 1, "parental_guide_enabled" to "local-value"),
            preference("wetrakr_settings", 1, "enable_tracking" to "yes")
        ),
        BackupPart.HISTORY to listOf(
            preference(BackupHistory.PROGRESS_RECENT, 1, "watch_progress_map" to "{}"),
            preference(BackupHistory.PENDING, 1, "pending" to "local-value")
        ),
        BackupPart.SECRETS to listOf(
            protected("danplus_seekr_key", 0, seekrKey),
            protected("scout_ask_keys", 2, """{"active":"gemini","configs":{"gemini":{"key":"scout-portable","model":"private-model-fixture","baseUrl":""},"other":{"key":"custom-provider-fixture","model":"custom","baseUrl":"https://fixture.invalid"}}}"""),
            protected("danplus_tmdb_key", 0, "tmdb-portable"),
            protected("danplus_wetrakr_client", 0, "wetrakr-client-portable"),
            preference("mdblist_settings", 1, "mdblist_api_key" to "mdb-portable"),
            preference("animeskip_settings", 1, "animeskip_client_id" to "animeskip-portable"),
            preference("layout_settings", 1, "custom_poster_url_pattern" to "poster-portable"),
            preference("debrid_settings", 1, "torbox_api_key" to "torbox-portable", "all_debrid_api_key" to "alldebrid-portable",
                "premiumize_api_key" to "premiumize-portable", "real_debrid_api_key" to "rd-portable", "access_token" to "rd-session"),
            preference("debrid_settings", 2, "real_debrid_api_key" to "rd-device|client|secret|rd-device-session"),
            BackupEntry(BackupStoreKind.PROFILE_STORE, "addon_preferences", 2,
                mapOf("installed_addon_urls" to BackupValue.Texts(setOf("https://example.invalid/key-portable/manifest.json")))),
            preference("trakt_auth_store", 1, "access_token" to "trakt-session"),
            protected("wetrakr_auth", 1, "wetrakr-session"),
            protected("mdblist_auth", 1, "mdb-oauth-session"),
            BackupEntry(BackupStoreKind.PREFS, "real_debrid_tokens", values = mapOf("refresh_token" to BackupValue.Text("rd-oauth-session"))),
            BackupEntry(BackupStoreKind.PREFS, "nuvio_simkl_auth", values = mapOf("token" to BackupValue.Text("simkl-session"))),
            BackupEntry(BackupStoreKind.PREFS, "server_configuration", values = mapOf("url" to BackupValue.Text("server-local")))
        )
    )

    @Test fun fullEnvelopeRoundTripOnNewClientAndRemapsPortableKeys() {
        val payload = OnlineBackupDocument.encode(owner, header, input, credentials = true)
        val envelope = PortableBackupEnvelope.sealOnline(payload, pin)
        assertFalse(envelope.contains("portable"))
        assertNull(PortableBackupEnvelope.inspect(envelope))
        val document = OnlineBackupDocument.decode(PortableBackupEnvelope.openOnline(envelope, pin), owner)
        assertEquals(listOf(BackupHistory.PROGRESS_RECENT), document.entries.getValue(BackupPart.HISTORY).map { it.store })
        assertFalse(payload.contains("-session"))
        assertFalse(payload.contains("local-value"))
        assertFalse(payload.contains("server-local"))
        assertFalse(payload.contains("private-avatar-fixture"))
        assertFalse(payload.contains("private-model-fixture"))
        assertFalse(payload.contains("custom-provider-fixture"))
        val restored = OnlineBackupDocument.restoreEntries(document, mapOf(2 to "dan", 1 to "other"))
        assertFalse(BackupPart.HISTORY in restored)
        val credentials = restored.getValue(BackupPart.SECRETS).associateBy { it.store }
        assertEquals(8, credentials.size)
        assertEquals(protected("danplus_seekr_key", 0, seekrKey), credentials["danplus_seekr_key"])
        assertFalse(payload.contains("scout-portable"))
        assertFalse("scout_ask_keys" in credentials)
        assertEquals(protected("danplus_tmdb_key", 0, "tmdb-portable"), credentials["danplus_tmdb_key"])
        assertEquals(4, credentials.getValue("debrid_settings").values.size)
        assertEquals(BackupValue.Text("mdb-portable"), credentials.getValue("mdblist_settings").values["mdblist_api_key"])
        assertEquals(BackupValue.Text("""["https://example.invalid/key-portable/manifest.json"]"""),
            credentials.getValue("addon_preferences").values["installed_addon_urls_ordered"])
        val cinema = restored.getValue(BackupPart.SETTINGS).single { it.store == CINEMA_SETTINGS_STORE }
        assertEquals(2, cinema.profileId)
        assertEquals(mapOf("language" to BackupValue.Text("DUBBED")), cinema.values)
        assertEquals(setOf("p2"), restored.getValue(BackupPart.PROFILES).single().values.keys)
    }

    @Test fun commonBackupNeverCopiesDeviceThumbnailOrCinemaQuality() {
        val technical = BackupEntry(BackupStoreKind.BOX_STORE, "seek_thumbnails",
            values = mapOf("seek_thumbnails_mode" to BackupValue.Text("ALL")))
        assertNull(OnlineBackupDocument.select(BackupPart.SETTINGS, technical, false))
        val cinema = preference(CINEMA_SETTINGS_STORE, 1, "quality" to "MAXIMUM", "language" to "DUBBED")
        assertEquals(mapOf("language" to BackupValue.Text("DUBBED")),
            OnlineBackupDocument.select(BackupPart.SETTINGS, cinema, false)!!.values)
    }

    @Test fun wrongPinDamagedCiphertextAndWrongAccountFailBeforeRestore() {
        val payload = OnlineBackupDocument.encode(owner, header, input, credentials = true)
        val envelope = PortableBackupEnvelope.sealOnline(payload, pin)
        assertThrows(WrongBackupPinException::class.java) { PortableBackupEnvelope.openOnline(envelope, "000000000000") }
        val corrupt = JSONObject(envelope)
        val data = corrupt.getString("data")
        corrupt.put("data", (if (data.startsWith("A")) "B" else "A") + data.drop(1))
        assertThrows(WrongBackupPinException::class.java) { PortableBackupEnvelope.openOnline(corrupt.toString(), pin) }
        assertThrows(BackupFormatException::class.java) { OnlineBackupDocument.decode(payload, "different-account") }
    }

    @Test fun missingOrAmbiguousProfilesFailAndOptInIsRequired() {
        val payload = OnlineBackupDocument.encode(owner, header, input, credentials = false)
        val document = OnlineBackupDocument.decode(payload, owner)
        assertFalse(BackupPart.SECRETS in document.entries)
        assertFalse(payload.contains("portable"))
        assertThrows(OnlineBackupProfilesUnavailable::class.java) {
            OnlineBackupDocument.restoreEntries(document, mapOf(1 to "other"))
        }
        assertThrows(OnlineBackupProfilesUnavailable::class.java) {
            OnlineBackupDocument.restoreEntries(document, mapOf(1 to "dan", 2 to "dan", 3 to "other"))
        }
        assertThrows(OnlineBackupProfilesUnavailable::class.java) {
            OnlineBackupDocument.decode(payload.replace("""serverProfileId\":\"other""", """serverProfileId\":\"dan"""), owner)
        }
    }

    @Test fun malformedEntryCannotBeSilentlyDroppedAndLegacyStillParses() {
        val payload = OnlineBackupDocument.encode(owner, header, input, credentials = true)
        assertThrows(BackupFormatException::class.java) {
            OnlineBackupDocument.decode(payload.replaceFirst("profile_store", "unrecognized"), owner)
        }
        val empty = OnlineBackupDocument.encode(owner, header,
            mapOf(BackupPart.PROFILES to input.getValue(BackupPart.PROFILES).filter { it.store == "profile_settings" }),
            credentials = false)
        assertThrows(BackupFormatException::class.java) { OnlineBackupDocument.decode(empty, owner) }
        val manual = BackupDocument(header.copy(parts = setOf(BackupPart.SETTINGS)), mapOf(BackupPart.SETTINGS to
            listOf(preference(CINEMA_SETTINGS_STORE, 1, "quality" to "MAXIMUM"))))
        val legacy = PortableBackupInput.parse(BackupFormat.encode(manual)) as PortableBackupInput.Legacy
        assertEquals(manual, legacy.document)
    }

    @Test fun legacyAskCredentialsAreDiscardedBeforeRestore() {
        val clean = OnlineBackupDocument.decode(OnlineBackupDocument.encode(owner, header, input, true), owner)
        val legacy = input.getValue(BackupPart.SECRETS).single { it.store == "scout_ask_keys" }
        val root = JSONObject(OnlineBackupDocument.encode(owner, header, input, true))
        val legacyEntries = clean.entries.getValue(BackupPart.SECRETS) + legacy
        root.put("credentials", org.json.JSONArray(BackupFormat.encodeEntries(legacyEntries).toString()))
        val decoded = OnlineBackupDocument.decode(root.toString(), owner)
        assertEquals(clean.entries, decoded.entries)
        val direct = clean.copy(entries = clean.entries + (BackupPart.SECRETS to legacyEntries))
        val restored = OnlineBackupDocument.restoreEntries(direct, mapOf(2 to "dan", 1 to "other"))
        assertFalse(restored.values.flatten().any { it.store == "scout_ask_keys" })
        assertTrue(PortableKey.available(legacy).isEmpty())
    }

    @Test fun selectiveCrossDeviceRestoreLetsUnselectedProfilesBeAbsentAndKeepsGlobalSlotOnce() {
        val document = OnlineBackupDocument.decode(OnlineBackupDocument.encode(owner, header, input, true), owner)
        val selected = OnlineRestoreSelection(setOf("dan"), setOf(PortableKey.TMDB, PortableKey.TORBOX,
            PortableKey.GEMINI), settings = false, extras = false)
        val restored = OnlineBackupDocument.restoreEntries(document, mapOf(3 to "dan"), selected)
        assertEquals(setOf(BackupPart.SECRETS), restored.keys)
        assertEquals(listOf(
            protected("danplus_tmdb_key", 0, "tmdb-portable"),
            preference("debrid_settings", 3, "torbox_api_key" to "torbox-portable")
        ), restored.getValue(BackupPart.SECRETS))
        assertThrows(OnlineBackupProfilesUnavailable::class.java) {
            OnlineBackupDocument.restoreEntries(document, mapOf(3 to "other"), selected)
        }
    }

    @Test fun settingsKeepCatalogCollectionAndAddonOrderAndExcludeKnownDeviceAndOpaqueFields() {
        val order = """["https://fixture.invalid/z/manifest.json","https://fixture.invalid/a/manifest.json"]"""
        val collections = """[{"id":"z","title":"Last in alphabet","folders":[]},{"id":"a","title":"First in alphabet","folders":[]}]"""
        val configuration = input + mapOf(
            BackupPart.SETTINGS to listOf(
                preference("layout_settings", 2, "home_catalog_order_keys" to """["b","a"]"""),
                preference("collections", 2, "collections_json" to collections),
                preference("plugin_settings", 2, "repositories" to "opaque", "scraper_settings" to "opaque"),
                preference("scout", 2, "send_to_trackers" to "local"),
                BackupEntry(BackupStoreKind.BOX_STORE, "device_ui_preferences_v2",
                    values = mapOf("automatic_quality_tier" to BackupValue.Text("local"),
                        "interface_experience" to BackupValue.Text("NUVIO_V2")))
            ),
            BackupPart.SECRETS to listOf(preference("addon_preferences", 2, "installed_addon_urls_ordered" to order))
        )
        val decoded = OnlineBackupDocument.decode(OnlineBackupDocument.encode(owner, header, configuration, true), owner)
        val selection = OnlineRestoreSelection(setOf("other"), emptySet(), settings = true, extras = true)
        val restored = OnlineBackupDocument.restoreEntries(decoded, mapOf(1 to "other"), selection)
        val settings = restored.getValue(BackupPart.SETTINGS).associateBy { it.store }
        assertEquals(setOf("layout_settings", "collections", "device_ui_preferences_v2"), settings.keys)
        assertEquals(preference("layout_settings", 1, "home_catalog_order_keys" to """["b","a"]"""), settings["layout_settings"])
        assertEquals(preference("collections", 1, "collections_json" to collections), settings["collections"])
        assertEquals(setOf("interface_experience"), settings.getValue("device_ui_preferences_v2").values.keys)
        assertEquals(preference("addon_preferences", 1, "installed_addon_urls_ordered" to order),
            restored.getValue(BackupPart.SECRETS).single())
    }

    @Test fun futureBackupSectionsFailBeforeAnOnlineEnvelopeIsCreated() {
        assertThrows(OnlineBackupSectionsUnsupported::class.java) {
            OnlineBackupDocument.encode(owner, header.copy(sections = mapOf("fixture" to false)), input, true)
        }
        assertThrows(OnlineBackupSectionsUnsupported::class.java) {
            OnlineBackupDocument.encode(owner, header, input + (BackupPart.DEVICE to listOf(
                BackupEntry(BackupStoreKind.SECTION, "fixture", text = "test")
            )), true)
        }
    }

    @Test fun onlinePinAllowsSixDigitsAndPreservesLongPins() {
        val payload = OnlineBackupDocument.encode(owner, header, input, true)
        val shortPin = "942681"
        val envelope = PortableBackupEnvelope.sealOnline(payload, shortPin)
        assertEquals(payload, PortableBackupEnvelope.openOnline(envelope, shortPin))
        assertThrows(WrongBackupPinException::class.java) { PortableBackupEnvelope.openOnline(envelope, "942682") }
        assertThrows(IllegalArgumentException::class.java) { PortableBackupEnvelope.sealOnline(payload, "94268") }
        val longPin = "942681035724"
        assertEquals(payload, PortableBackupEnvelope.openOnline(PortableBackupEnvelope.sealOnline(payload, longPin), longPin))
    }

    @Test fun representativeEnvelopeFitsAtTheLimitAndOversizeDoesNotReplaceThePriorCopy() {
        fun payload(padding: Int) = OnlineBackupDocument.encode(owner, header, input + (BackupPart.SETTINGS to listOf(
            preference("collections", 1, "collections_json" to
                """[{"id":"large","title":"${"x".repeat(padding)}","folders":[]}]""")
        )), true)
        val large = payload(3 * 1024 * 1024)
        val saved = PortableBackupEnvelope.sealOnline(large, "942681")
        assertTrue(saved.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024)
        assertEquals(large, PortableBackupEnvelope.openOnline(saved, "942681"))
        val base = payload(0)
        val baseSize = PortableBackupEnvelope.sealOnline(base, pin).toByteArray(Charsets.UTF_8).size
        val padding = (PortableBackupEnvelope.MAX_ONLINE_BYTES - baseSize) / 4 * 3
        val content = payload(padding)
        var nearLimit = PortableBackupEnvelope.sealOnline(content, pin)
        val original = nearLimit
        assertTrue(nearLimit.toByteArray(Charsets.UTF_8).size in (PortableBackupEnvelope.MAX_ONLINE_BYTES - 3)..PortableBackupEnvelope.MAX_ONLINE_BYTES)
        assertEquals(content, PortableBackupEnvelope.openOnline(nearLimit, pin))
        assertThrows(OnlineBackupTooLarge::class.java) {
            nearLimit = PortableBackupEnvelope.sealOnline(payload(padding + 3), pin)
        }
        assertEquals(original, nearLimit)
    }

    private fun protected(store: String, slot: Int, text: String) =
        BackupEntry(BackupStoreKind.PROTECTED, store, slot, text = text)

    private fun preference(store: String, slot: Int, vararg values: Pair<String, String>) =
        BackupEntry(BackupStoreKind.PROFILE_STORE, store, slot, values.toMap().mapValues { BackupValue.Text(it.value) })

    @Test fun legacyOnlineBackupDoesNotRestoreAnotherDevicesSourceRules() {
        val common = OnlineBackupDocument.decode(
            OnlineBackupDocument.encode(owner, header, input, credentials = false), owner)
        val legacy = common.copy(entries = common.entries + (BackupPart.SETTINGS to
            (common.entries.getValue(BackupPart.SETTINGS) + listOf(
                preference("player_settings", 1, "stream_auto_play_regex" to "REMUX"),
                preference("debrid_settings", 1, "stream_preferences" to "{}")
            ))))
        val text = kotlinx.serialization.json.buildJsonObject {
            put("owner", kotlinx.serialization.json.JsonPrimitive(owner))
            put("document", kotlinx.serialization.json.Json.parseToJsonElement(BackupFormat.encode(legacy)))
            put("credentials", BackupFormat.encodeEntries(emptyList()))
        }.toString()
        val decoded = OnlineBackupDocument.decode(text, owner)
        assertEquals(common, decoded)
    }
    @Test fun individualBackupRejectsGlobalAndForeignDataAndRemapsOnlyStableProfile() {
        val scope = IndividualBackupScope(owner, "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb", 1, "Individual")
        val mine = preference("wetrakr_settings", 1, "enable_tracking" to "yes")
        val other = preference("wetrakr_settings", 2, "enable_tracking" to "foreign")
        assertThrows(IllegalArgumentException::class.java) {
            IndividualBackupDocument.encode(scope, header, mapOf(BackupPart.SETTINGS to listOf(mine, other)), false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IndividualBackupDocument.encode(scope, header, mapOf(BackupPart.SETTINGS to listOf(mine),
                BackupPart.SECRETS to listOf(protected("danplus_seekr_key", 0, seekrKey))), true)
        }
        val payload = IndividualBackupDocument.encode(scope, header, mapOf(BackupPart.SETTINGS to listOf(mine)), false)
        val envelope = PortableBackupEnvelope.sealOnline(payload, pin)
        val destination = scope.copy(slot = 3)
        val document = IndividualBackupDocument.decode(PortableBackupEnvelope.openOnline(envelope, pin), destination)
        assertEquals(listOf("Individual"), document.header.profileNames)
        val choice = OnlineRestoreSelection(setOf(scope.profile), emptySet(), true, false)
        val restored = IndividualBackupDocument.restoreEntries(document, destination, choice)
        assertEquals(listOf(mine.copy(profileId = 3)), restored.getValue(BackupPart.SETTINGS))
        assertThrows(IllegalArgumentException::class.java) {
            IndividualBackupDocument.decode(payload, destination.copy(profile = "cccccccc-cccc-cccc-cccc-cccccccccccc"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            IndividualBackupDocument.restoreEntries(document, destination, choice.copy(profiles = emptySet()))
        }
    }

}
