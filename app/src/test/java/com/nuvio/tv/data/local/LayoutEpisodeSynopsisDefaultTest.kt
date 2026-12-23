package com.nuvio.tv.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.nuvio.tv.core.profile.ProfileManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutEpisodeSynopsisDefaultTest {
    @Test fun `the synopsis under the row is on until a profile turns it off`() = runTest {
        val active = MutableStateFlow(1)
        val manager = mockk<ProfileManager> {
            every { activeProfileId } returns active
            every { activeProfileReady } returns MutableStateFlow(true)
            every { profileSelectionRevision } returns MutableStateFlow(0L)
            every { profileHistoryGenerationChanges } returns MutableStateFlow(0L)
        }
        val factory = mockk<ProfileDataStoreFactory>()
        val fresh = MutableStateFlow<Preferences>(emptyPreferences())
        val switchedOff = MutableStateFlow<Preferences>(preferencesOf(booleanPreferencesKey("episode_synopsis_under_row") to false))
        every { factory.get(1, "layout_settings") } returns mockk<DataStore<Preferences>> {
            every { data } returns fresh
            coEvery { updateData(any()) } coAnswers {
                val transform = firstArg<suspend (Preferences) -> Preferences>()
                transform(fresh.value).also { fresh.value = it }
            }
        }
        every { factory.get(2, "layout_settings") } returns mockk<DataStore<Preferences>> {
            every { data } returns switchedOff
            coEvery { updateData(any()) } coAnswers {
                val transform = firstArg<suspend (Preferences) -> Preferences>()
                transform(switchedOff.value).also { switchedOff.value = it }
            }
        }
        val layout = LayoutPreferenceDataStore(factory, manager)
        try {
            assertTrue(layout.episodeSynopsisUnderRow.first())
            active.value = 2
            assertFalse(layout.episodeSynopsisUnderRow.first())
            active.value = 1
            assertTrue(layout.episodeSynopsisUnderRow.first())
        } finally {
            runCatching {
                val field = LayoutPreferenceDataStore::class.java.getDeclaredField("scope").apply { isAccessible = true }
                (field.get(layout) as kotlinx.coroutines.CoroutineScope).cancel()
            }
        }
    }
}
