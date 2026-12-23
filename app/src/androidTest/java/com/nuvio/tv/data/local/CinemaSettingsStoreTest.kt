package com.nuvio.tv.data.local

import android.content.ContextWrapper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaPreferences
import com.nuvio.tv.core.player.CinemaQuality
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CinemaSettingsStoreTest {
    @Test
    fun repeatedSaveDisableAndProfileSwitchDoNotWriteLegacySettings() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val files = File(context.cacheDir, "cinema-test-${UUID.randomUUID()}").apply { mkdirs() }
        val factory = ProfileDataStoreFactory(object : ContextWrapper(context) {
            override fun getFilesDir() = files
        })
        val store = CinemaSettingsStore(factory)
        val existingMode = stringPreferencesKey("stream_auto_play_mode")
        val legacy = factory.get(1, "player_settings")
        legacy.edit { it[existingMode] = "REGEX_MATCH" }
        assertEquals(CinemaPreferences(), store.preferences(1).first())

        val configured = CinemaPreferences(
            enabled = true,
            quality = CinemaQuality.MAXIMUM,
            fallback = CinemaFallback.ASK,
            limitToFullHd = true
        )
        store.save(1, configured)
        store.save(1, configured)
        assertEquals(configured, store.preferences(1).first())
        store.rememberSeriesLanguage(1, "tt0000002", CinemaLanguage.DUBBED)
        assertNull(store.preferences(1).first().language)
        assertEquals(CinemaLanguage.DUBBED, store.seriesLanguage(1, "tt0000002"))
        store.rememberLanguage(1, CinemaLanguage.SUBTITLED)

        assertEquals(CinemaPreferences(), store.preferences(2).first())
        assertNull(store.seriesLanguage(2, "tt0000002"))
        assertEquals(CinemaLanguage.SUBTITLED, store.preferences(1).first().language)
        legacy.edit { it[existingMode] = "MANUAL" }
        val disabled = store.preferences(1).first().copy(enabled = false)
        store.save(1, disabled)
        store.rememberLanguage(1, CinemaLanguage.DUBBED)
        assertEquals(disabled, store.preferences(1).first())
        assertEquals("MANUAL", legacy.data.first()[existingMode])
    }
}
