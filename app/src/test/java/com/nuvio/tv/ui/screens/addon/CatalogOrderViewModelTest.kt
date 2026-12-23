package com.nuvio.tv.ui.screens.addon

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.HomeCatalogSettingsSyncService
import com.nuvio.tv.data.local.*
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogOrderViewModelTest {
    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun cleanup() = Dispatchers.resetMain()

    private class MemoryStore : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test fun homeEditorRejectsStaleWritesAndKeepsHiddenRowsInOrder() = runTest {
        val revision = MutableStateFlow(0L)
        val manager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileReady } returns MutableStateFlow(true)
            every { profileSelectionRevision } returns revision
        }
        val store = MemoryStore()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "layout_settings") } returns store
        val layout = LayoutPreferenceDataStore(factory, manager)
        val keys = listOf("a", "b", "c")
        layout.setHomeCatalogOrderKeys(keys)
        layout.setFollowAddonsOrder(true)
        val initial = layout.observeHomeOrderSnapshot().first()
        assertTrue(layout.saveDraftHomeOrder(initial, keys, keys, hideFromHome = "b"))
        assertFalse(layout.saveDraftHomeOrder(initial, keys, keys, hideFromHome = "c"))
        val hidden = layout.observeHomeOrderSnapshot().first()
        assertTrue(hidden.followAddonsOrder)
        assertEquals(setOf("b"), hidden.settings.disabledKeys)
        assertEquals(keys, hidden.settings.orderKeys)
        assertTrue(layout.saveDraftHomeOrder(hidden, keys, keys.reversed(), manualFromHome = true))
        val moved = layout.observeHomeOrderSnapshot().first()
        assertFalse(moved.followAddonsOrder)
        assertTrue(moved.manualOrder)
        assertEquals(keys.reversed(), moved.settings.orderKeys)
        assertEquals(setOf("b"), moved.settings.disabledKeys)
        revision.value++
        assertFalse(layout.saveDraftHomeOrder(moved, keys.reversed(), keys, manualFromHome = true))
    }

    @Test fun visibilitySwitchUsesTheCapturedOwnerAndKeepsTheSavedOrder() = runTest {
        val revision = MutableStateFlow(0L)
        val manager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileReady } returns MutableStateFlow(true)
            every { profileSelectionRevision } returns revision
        }
        val store = MemoryStore()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(1, "layout_settings") } returns store
        val layout = LayoutPreferenceDataStore(factory, manager)
        val keys = listOf("a", "b", "c")
        layout.setHomeCatalogOrderKeys(keys)
        layout.setFollowAddonsOrder(true)
        val before = layout.observeHomeOrderSnapshot().first()
        assertTrue(layout.setHomeDraftVisibility(before, "b", false) { true })
        assertFalse(layout.setHomeDraftVisibility(before, "c", false) { true })
        val hidden = layout.observeHomeOrderSnapshot().first()
        assertEquals(setOf("b"), hidden.settings.disabledKeys)
        assertEquals(keys, hidden.settings.orderKeys)
        assertTrue(hidden.followAddonsOrder)
        assertTrue(layout.setHomeDraftVisibility(hidden, "b", true) { true })
        val visible = layout.observeHomeOrderSnapshot().first()
        assertTrue(visible.settings.disabledKeys.isEmpty())
        revision.value++
        assertFalse(layout.setHomeDraftVisibility(visible, "a", false) { true })
        assertFalse(layout.setHomeDraftVisibility(layout.observeHomeOrderSnapshot().first(), "a", false) { false })
    }

    @Test fun visibilityAndFollowWritesRejectStaleProfileAndPreserveUnknownKeys() = runTest {
        val active = MutableStateFlow(1)
        val revision = MutableStateFlow(0L)
        val manager = mockk<ProfileManager> {
            every { activeProfileId } returns active
            every { activeProfileReady } returns MutableStateFlow(true)
            every { profileSelectionRevision } returns revision
        }
        val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), "layout_settings") } answers { stores.getValue(firstArg()) }
        val layout = LayoutPreferenceDataStore(factory, manager)
        layout.setDisabledHomeCatalogKeys(listOf("legacy", "not-loaded"))
        val before = layout.observeHomeOrderSnapshot().first()
        assertTrue(layout.setHomeDraftVisibility(before, "new", true, "legacy") { true })
        val restored = layout.observeHomeOrderSnapshot().first()
        assertEquals(setOf("not-loaded"), restored.settings.disabledKeys)
        assertTrue(layout.setHomeFollowOrder(restored, true))
        val captured = layout.observeHomeOrderSnapshot().first()
        active.value = 2
        revision.value++
        assertFalse(layout.setHomeDraftVisibility(captured, "new", false) { true })
        assertFalse(layout.setHomeFollowOrder(captured, false))
        assertTrue(layout.observeHomeOrderSnapshot().first().settings.disabledKeys.isEmpty())
        assertFalse(layout.observeHomeOrderSnapshot().first().followAddonsOrder)
        active.value = 1
        revision.value++
        assertEquals(setOf("not-loaded"), layout.observeHomeOrderSnapshot().first().settings.disabledKeys)
        assertTrue(layout.observeHomeOrderSnapshot().first().followAddonsOrder)
    }

    @Test fun sharedAddonsKeepInheritedOrderUntilExplicitLocalSave() = runTest {
        val active = MutableStateFlow(2)
        val revision = MutableStateFlow(0L)
        val manager = mockk<ProfileManager> {
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns revision
            every { profiles } returns MutableStateFlow(listOf(
                UserProfile(id = 1, name = "Primary", avatarColorHex = "#112233"),
                UserProfile(id = 2, name = "Shared", avatarColorHex = "#334455", usesPrimaryAddons = true)
            ))
        }
        val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), "layout_settings") } answers { stores.getValue(firstArg()) }
        val layout = LayoutPreferenceDataStore(factory, manager)
        val key = stringPreferencesKey("home_catalog_order_keys")
        stores.getValue(1).updateData { it.toMutablePreferences().apply { this[key] = "[\"a\",\"b\"]" } }
        assertEquals(listOf("a", "b"), layout.homeCatalogOrderKeys.first())
        val before = layout.observeHomeOrderSnapshot().first()
        assertFalse(before.manualOrder)
        assertTrue(layout.saveDraftHomeOrder(before, listOf("a", "b"), listOf("b", "a")))
        assertTrue(layout.observeHomeDisplayOrder().first().manualOrder)
        assertEquals(listOf("b", "a"), layout.homeCatalogOrderKeys.first())
        active.value = 1; revision.value++
        assertEquals(listOf("a", "b"), layout.homeCatalogOrderKeys.first())
        assertFalse(layout.observeHomeDisplayOrder().first().manualOrder)
    }

    @Test fun `reordering and enable controls persist without crossing profile boundaries`() = runTest {
        val active = MutableStateFlow(1)
        val revision = MutableStateFlow(0L)
        val manager = mockk<ProfileManager> {
            every { activeProfileReady } returns MutableStateFlow(true)
            every { activeProfileId } returns active
            every { profileSelectionRevision } returns revision
            every { profiles } returns MutableStateFlow(listOf(
                UserProfile(id = 1, name = "Primary", avatarColorHex = "#112233"),
                UserProfile(id = 2, name = "Independent", avatarColorHex = "#334455", usesPrimaryAddons = false)
            ))
        }
        val stores = mapOf(1 to MemoryStore(), 2 to MemoryStore())
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), "layout_settings") } answers { stores.getValue(firstArg()) }
        val layout = LayoutPreferenceDataStore(factory, manager)
        val addon = Addon("a", "Addon", version = "1", description = null, logo = null,
            baseUrl = "https://example.test", catalogs = listOf(
                CatalogDescriptor(ContentType.MOVIE, id = "one", name = "One"),
                CatalogDescriptor(ContentType.MOVIE, id = "two", name = "Two"),
                CatalogDescriptor(ContentType.MOVIE, id = "three", name = "Three")
            ), types = listOf(ContentType.MOVIE), resources = emptyList())
        val addons = mockk<AddonRepository> {
            every { getInstalledAddons() } returns flowOf(listOf(addon))
            coEvery { installedAddonsForOrderSync(any(), false) } returns listOf(addon)
        }
        val collections = mockk<CollectionsDataStore> {
            every { this@mockk.collections } returns flowOf(emptyList())
            coEvery { getCollections(any()) } returns emptyList()
        }
        val sync = mockk<HomeCatalogSettingsSyncService>(relaxed = true)
        every { sync.orderSyncUser(any()) } returns "account"
        val vm = CatalogOrderViewModel(addons, collections, layout, sync, mockk { every { this@mockk.addons } returns flowOf(emptyList()) })
        try {
            advanceUntilIdle()
            val initial = vm.uiState.value.items
            assertEquals(listOf("One", "Two", "Three"), initial.map { it.catalogName })
            vm.moveUp(initial.first().key) // Boundary is a no-op.
            advanceUntilIdle()
            assertTrue(layout.homeCatalogOrderKeys.first().isEmpty())
            assertFalse(layout.observeHomeOrderSnapshot().first().manualOrder)
            vm.moveUp(initial[1].key)
            advanceUntilIdle()
            assertTrue(layout.homeCatalogOrderKeys.first().isEmpty())
            assertEquals(listOf(initial[1].key, initial[0].key, initial[2].key), vm.orderDraft.value?.keys)
            vm.cancelOrder()
            assertNull(vm.orderDraft.value)
            assertTrue(layout.homeCatalogOrderKeys.first().isEmpty())
            vm.moveUp(initial[1].key)
            vm.saveOrder()
            advanceUntilIdle()
            assertEquals(listOf(initial[1].key, initial[0].key, initial[2].key), layout.homeCatalogOrderKeys.first())
            assertTrue(layout.observeHomeOrderSnapshot().first().manualOrder)
            assertTrue(layout.observeHomeDisplayOrder().first().manualOrder)
            verify(exactly = 1) { sync.triggerOrderPush(1 to 0L, "account") }
            vm.toggleCatalogEnabled(initial[1].disableKey)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.items.first().isDisabled)
            vm.moveDown(initial[1].key)
            revision.value++
            vm.saveOrder()
            advanceUntilIdle()
            assertEquals(initial[1].key, layout.homeCatalogOrderKeys.first().first())
            assertTrue(vm.orderFailed.value)
            verify(exactly = 2) { sync.triggerOrderPush(any(), any()) }
            val baseline = layout.observeHomeOrderSnapshot().first()
            val concurrentOrder = initial.reversed().map { it.key }
            layout.setHomeCatalogOrderKeys(concurrentOrder)
            assertFalse(layout.saveDraftHomeOrder(baseline, baseline.settings.orderKeys, initial.map { it.key }))
            assertEquals(concurrentOrder, layout.homeCatalogOrderKeys.first())
            layout.setHomeCatalogOrderKeys(baseline.settings.orderKeys)
            active.value = 2
            advanceUntilIdle()
            assertEquals(initial.map { it.key }, vm.uiState.value.items.map { it.key })
            assertFalse(vm.uiState.value.items.any { it.isDisabled })
            assertFalse(layout.observeHomeDisplayOrder().first().manualOrder)
            active.value = 1
            advanceUntilIdle()
            assertEquals(initial[1].key, vm.uiState.value.items.first().key)
            assertTrue(vm.uiState.value.items.first().isDisabled)
            vm.toggleFollowAddonsOrder(true)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.items.any { it.canMoveUp || it.canMoveDown })
            assertFalse(layout.observeHomeDisplayOrder().first().manualOrder)
            vm.toggleFollowAddonsOrder(false)
            advanceUntilIdle()
            assertTrue(layout.observeHomeDisplayOrder().first().manualOrder)
        } finally { vm.viewModelScope.cancel() }
    }
}
