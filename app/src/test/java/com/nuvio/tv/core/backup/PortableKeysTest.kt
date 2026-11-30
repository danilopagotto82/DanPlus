package com.nuvio.tv.core.backup

import com.nuvio.tv.core.scout.ask.AskKeysCodec
import com.nuvio.tv.core.scout.ask.AskProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableKeysTest {
    private val incoming = BackupValue.Text("synthetic-new")
    private val existing = BackupValue.Text("synthetic-existing")

    @Test fun multipleTargetsAreBoundByStableIdBeforeAnyCopy() {
        val slots = mapOf(1 to "source", 2 to "target-A", 4 to "target-B")
        val source = 1 to "source"
        assertEquals(setOf(4, 2), keyShareTargets(slots, source, listOf(4 to "target-B", 2 to "target-A")))
        for (invalid in listOf(listOf(2 to "old-profile"), listOf(2 to null), listOf(4 to "target-B", 4 to "target-B"),
            listOf(1 to "source"), listOf(3 to "target-B"))) {
            assertThrows(OnlineBackupProfilesUnavailable::class.java) { keyShareTargets(slots, source, invalid) }
        }
    }

    @Test fun missingReplacementAndOAuthPerDestination() {
        val destinations = listOf(null, BackupValue.Text(""), existing, BackupValue.Text(" rd-device|synthetic "))
        assertEquals(listOf(true, true, false, false),
            destinations.map { canShareKey(PortableKey.REAL_DEBRID, incoming, it, replace = false) })
        assertEquals(listOf(true, true, true, false),
            destinations.map { canShareKey(PortableKey.REAL_DEBRID, incoming, it, replace = true) })
        assertFalse(canShareKey(PortableKey.REAL_DEBRID, destinations.last(), null, replace = true))
        assertFalse(canShareKey(PortableKey.PREMIUMIZE, incoming, incoming, replace = true))
        assertFalse(canShareKey(PortableKey.MDBLIST, BackupValue.Whole(42), null, replace = true))
    }

    @Test fun askCopiesJustSelectedKeysAndPreservesModelsEndpointsAndActiveProvider() {
        val source = """{"active":"gemini","configs":{"gemini":{"key":"source-key","model":"source","baseUrl":""},"claude":{"key":"claude-source","model":"","baseUrl":""},"groq":{"key":"groq-source","model":"","baseUrl":""}}}"""
        val target = """{"active":"claude","configs":{"gemini":{"key":"destination","model":"destination-model","baseUrl":""},"claude":{"key":"unchanged","model":"","baseUrl":""},"other":{"key":"custom","model":"local","baseUrl":"https://fixture.invalid"}}}"""
        val selected = setOf(PortableKey.GEMINI, PortableKey.GROQ)
        val missing = AskKeysCodec.decode(mergeAskKeys(source, target, selected, replace = false))
        assertEquals("destination", missing.configs.getValue(AskProvider.GEMINI).key)
        assertEquals("groq-source", missing.configs.getValue(AskProvider.GROQ).key)
        val replaced = AskKeysCodec.decode(mergeAskKeys(source, target, selected, replace = true))
        assertEquals("source-key", replaced.configs.getValue(AskProvider.GEMINI).key)
        assertEquals("destination-model", replaced.configs.getValue(AskProvider.GEMINI).model)
        assertEquals("unchanged", replaced.configs.getValue(AskProvider.CLAUDE).key)
        assertEquals("https://fixture.invalid", replaced.configs.getValue(AskProvider.OTHER).baseUrl)
        assertEquals(AskProvider.CLAUDE, replaced.active)
        assertNull(mergeAskKeys(source, target, setOf(PortableKey.GEMINI), replace = false))
    }

    @Test fun manualRoundTripPreservesSingleGlobalSlotsAndOmitsSessionsOnExport() {
        val globals = PortableKey.entries.filter(PortableKey::global)
        assertEquals(setOf(PortableKey.SEEKR, PortableKey.TMDB, PortableKey.WETRAKR_CLIENT), globals.toSet())
        val entries = globals.map { key ->
            val spec = checkNotNull(BackupCatalog.spec(key.kind, key.store))
            assertFalse(BackupCatalog.validProtectedSlot(spec, null))
            assertFalse(BackupCatalog.validProtectedSlot(spec, -1))
            assertFalse(BackupCatalog.validProtectedSlot(spec, 1))
            assertTrue(BackupCatalog.validProtectedSlot(spec, 0))
            BackupEntry(key.kind, key.store, 0, text = "synthetic")
        }
        val header = BackupHeader(1, "3.1.0", BackupDevice("", "", 0), listOf("A", "B"), setOf(BackupPart.SECRETS))
        val sealed = BackupCrypto.seal(BackupFormat.encodeEntries(entries).toString(), "127645389012")
        val decoded = BackupFormat.decode(BackupFormat.encode(BackupDocument(header, emptyMap(), sealed)))
        assertEquals(entries, BackupFormat.decodeEntries(kotlinx.serialization.json.Json.parseToJsonElement(
            BackupCrypto.open(checkNotNull(decoded.sealedSecrets), "127645389012")
        )))
        assertNull(BackupCatalog.localExport(BackupPart.SECRETS,
            BackupEntry(BackupStoreKind.PROTECTED, "wetrakr_auth", 1, text = "synthetic-oauth")))
        assertEquals(mapOf("torbox_api_key" to incoming), BackupCatalog.localExport(BackupPart.SECRETS,
            BackupEntry(BackupStoreKind.PROFILE_STORE, "debrid_settings", 1, mapOf(
                "torbox_api_key" to incoming, "real_debrid_api_key" to BackupValue.Text("rd-device|synthetic"),
                "refresh_token" to BackupValue.Text("synthetic-oauth")
            )))?.values)
    }
}
