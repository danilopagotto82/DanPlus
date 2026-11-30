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
                "profiles_json" to BackupValue.Text("""[{"id":1,"serverProfileId":"dan"},{"id":2,"serverProfileId":"other"}]""")
            )),
            BackupEntry(BackupStoreKind.PREFS, "profile_local_avatars", values = mapOf("p1" to BackupValue.Text("avatar")))
        ),
        BackupPart.SETTINGS to listOf(
            preference(CINEMA_SETTINGS_STORE, 1, "quality" to "MAXIMUM"),
            preference("player_settings", 1, "parental_guide_enabled" to "local-value"),
            preference("wetrakr_settings", 1, "enable_tracking" to "yes")
        ),
        BackupPart.HISTORY to listOf(
            preference(BackupHistory.PROGRESS_RECENT, 1, "watch_progress_map" to "{}"),
            preference(BackupHistory.PENDING, 1, "pending" to "local-value")
        ),
        BackupPart.SECRETS to listOf(
            protected("danplus_seekr_key", 0, seekrKey),
            protected("scout_ask_keys", 2, """{"active":"gemini","configs":{"gemini":{"key":"scout-portable","model":"","baseUrl":""}}}"""),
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
        val restored = OnlineBackupDocument.restoreEntries(document, mapOf(2 to "dan", 1 to "other"))
        assertFalse(BackupPart.HISTORY in restored)
        val credentials = restored.getValue(BackupPart.SECRETS).associateBy { it.store }
        assertEquals(9, credentials.size)
        assertEquals(protected("danplus_seekr_key", 0, seekrKey), credentials["danplus_seekr_key"])
        assertTrue(credentials.getValue("scout_ask_keys").text!!.contains("scout-portable"))
        assertEquals(1, credentials.getValue("scout_ask_keys").profileId)
        assertEquals(protected("danplus_tmdb_key", 0, "tmdb-portable"), credentials["danplus_tmdb_key"])
        assertEquals(4, credentials.getValue("debrid_settings").values.size)
        assertEquals(BackupValue.Text("mdb-portable"), credentials.getValue("mdblist_settings").values["mdblist_api_key"])
        assertEquals(BackupValue.Text("""["https://example.invalid/key-portable/manifest.json"]"""),
            credentials.getValue("addon_preferences").values["installed_addon_urls_ordered"])
        assertEquals(2, restored.getValue(BackupPart.SETTINGS).single { it.store == CINEMA_SETTINGS_STORE }.profileId)
        assertEquals(setOf("p2"), restored.getValue(BackupPart.PROFILES).single().values.keys)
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

    private fun protected(store: String, slot: Int, text: String) =
        BackupEntry(BackupStoreKind.PROTECTED, store, slot, text = text)

    private fun preference(store: String, slot: Int, vararg values: Pair<String, String>) =
        BackupEntry(BackupStoreKind.PROFILE_STORE, store, slot, values.toMap().mapValues { BackupValue.Text(it.value) })
}
