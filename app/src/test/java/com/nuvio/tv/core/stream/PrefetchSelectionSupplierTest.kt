package com.nuvio.tv.core.stream

import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.data.local.*
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

class PrefetchSelectionSupplierTest {
    private fun legacySupplier(
        settings: PlayerSettingsDataStore,
        addons: AddonRepository,
        debrid: DebridSettingsDataStore,
        badges: StreamBadgePresentation,
        servers: com.nuvio.tv.data.mediaserver.ServerStreams
    ): PrefetchSelectionSupplier {
        val profiles = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns kotlinx.coroutines.flow.MutableStateFlow(1)
            every { activeProfileReady } returns kotlinx.coroutines.flow.MutableStateFlow(true)
            every { profileSelectionRevision } returns kotlinx.coroutines.flow.MutableStateFlow(5L)
            every { profileHistoryGenerationChanges } returns kotlinx.coroutines.flow.MutableStateFlow(7L)
            every { activeProfile } returns mockk {
                every { id } returns 1
                every { serverProfileId } returns "fixture"
            }
        }
        val cinema = mockk<CinemaSettingsStore>()
        coEvery { cinema.automaticEntryPreferences(1, any()) } returns null
        return PrefetchSelectionSupplier(settings, addons, mockk(), debrid, badges, servers, cinema, profiles)
    }

    @Test fun prefetchRequiresRequestedOwnerReadinessAndSameRevision() {
        val ready = kotlinx.coroutines.flow.MutableStateFlow(true)
        val revision = kotlinx.coroutines.flow.MutableStateFlow(5L)
        val generation = kotlinx.coroutines.flow.MutableStateFlow(7L)
        val activeId = kotlinx.coroutines.flow.MutableStateFlow(1)
        val profiles = mockk<com.nuvio.tv.core.profile.ProfileManager> {
            every { activeProfileId } returns activeId
            every { activeProfileReady } returns ready
            every { profileSelectionRevision } returns revision
            every { profileHistoryGenerationChanges } returns generation
            every { activeProfile } returns mockk {
                every { id } returns 1
                every { serverProfileId } returns "first"
            }
        }
        assertNull(PrefetchOwner.capture(profiles, 2))
        val owner = requireNotNull(PrefetchOwner.capture(profiles, 1))
        ready.value = false
        assertFalse(owner.current(profiles))
        ready.value = true
        revision.value++
        assertFalse(owner.current(profiles))
        val renewed = requireNotNull(PrefetchOwner.capture(profiles, null))
        assertTrue(renewed.current(profiles))
        generation.value++
        assertFalse(renewed.current(profiles))
        val afterRetirement = requireNotNull(PrefetchOwner.capture(profiles, 1))
        assertTrue(afterRetirement.current(profiles))
        activeId.value = 2
        assertFalse(afterRetirement.current(profiles))
        assertNull(PrefetchOwner.capture(profiles, 1))
        generation.value++
        activeId.value = 1
        assertFalse(afterRetirement.current(profiles))
        val afterReturn = requireNotNull(PrefetchOwner.capture(profiles, 1))
        assertTrue(afterReturn.current(profiles))
        every { profiles.activeProfile } returns mockk {
            every { id } returns 1
            every { serverProfileId } returns "second"
        }
        assertFalse(afterReturn.current(profiles))
    }

    @Test fun `ranking preserves the chosen direct stream without opening a grab URL`() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 100
        try {
            val settings = mockk<PlayerSettingsDataStore>()
            every { settings.playerSettings } returns flowOf(PlayerSettings(
                streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
                streamAutoPlaySource = StreamAutoPlaySource.ALL_SOURCES,
                streamAutoPlayReuseBingeGroup = false
            ))
            val addons = mockk<AddonRepository>()
            every { addons.getInstalledAddons() } returns flowOf(emptyList())
            val debrid = mockk<DebridSettingsDataStore>()
            every { debrid.settings } returns flowOf(DebridSettings())
            val badges = mockk<StreamBadgePresentation>()
            coEvery { badges.badgesFor(any()) } returns emptyList()
            val supplier = legacySupplier(settings, addons, debrid, badges, mockk(relaxed = true))
            val stream = Stream("Test", "Test", null,
                "http://127.0.0.1:${server.localPort}/grab", null, null, null, null, null, "Test", null)
            val result = supplier.rankForPrefetch(listOf(AddonStreams("Test", null, listOf(stream))), "title", null, null)
            assertEquals(stream, result?.winner)
            assertEquals(SourcePrefetchPhase.RANKED, supplier.rankedSignal("test", checkNotNull(result)).phase)
            try {
                server.accept().use { fail("Ranking opened a media connection") }
            } catch (_: SocketTimeoutException) { /* No speculative connection. */ }
        } finally { server.close() }
    }

    @Test fun `ranking names the server stream when a server has the title`() = runBlocking {
        val settings = mockk<PlayerSettingsDataStore>()
        every { settings.playerSettings } returns flowOf(PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
            streamAutoPlaySource = StreamAutoPlaySource.ALL_SOURCES,
            streamAutoPlayReuseBingeGroup = false
        ))
        val addons = mockk<AddonRepository>()
        every { addons.getInstalledAddons() } returns flowOf(emptyList())
        val debrid = mockk<DebridSettingsDataStore>()
        every { debrid.settings } returns flowOf(DebridSettings())
        val badges = mockk<StreamBadgePresentation>()
        coEvery { badges.badgesFor(any()) } returns emptyList()
        val supplier = legacySupplier(settings, addons, debrid, badges, mockk(relaxed = true))
        val addonStream = Stream("2160p", "Addon", null, "https://example.com/a.mkv", null, null, null, null, null, "Addon", null)
        val serverStream = Stream("1080p", null, null, null, null, null, null, null, null, "Jellyfin · Den", null).copy(
            serverTarget = com.nuvio.tv.data.mediaserver.ServerPlaybackTarget(
                com.nuvio.tv.data.mediaserver.ServerItemRef("c1", "i1"),
                mediaSourceId = "ms1"
            )
        )

        val result = supplier.rankForPrefetch(
            listOf(AddonStreams("Addon", null, listOf(addonStream)), AddonStreams("Jellyfin · Den", null, listOf(serverStream))),
            "title", null, null
        )

        assertEquals(serverStream, result?.winner)
        assertEquals(SourcePrefetchPhase.RANKED, supplier.rankedSignal("test", checkNotNull(result)).phase)
    }

    @Test fun `with two servers the preferred one is ranked first, as on the stream screen`() = runBlocking {
        val settings = mockk<PlayerSettingsDataStore>()
        every { settings.playerSettings } returns flowOf(PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
            streamAutoPlaySource = StreamAutoPlaySource.ALL_SOURCES,
            streamAutoPlayReuseBingeGroup = false
        ))
        val addons = mockk<AddonRepository>()
        every { addons.getInstalledAddons() } returns flowOf(emptyList())
        val debrid = mockk<DebridSettingsDataStore>()
        every { debrid.settings } returns flowOf(DebridSettings())
        val badges = mockk<StreamBadgePresentation>()
        coEvery { badges.badgesFor(any()) } returns emptyList()
        val servers = mockk<com.nuvio.tv.data.mediaserver.ServerStreams>()
        every { servers.preferredSourceNames("movie", "tt1") } returns setOf("Silo · Den")
        val supplier = legacySupplier(settings, addons, debrid, badges, servers)
        fun serverStream(label: String, item: String) = Stream("1080p", null, null, null, null, null, null, null, null, label, null).copy(
            serverTarget = com.nuvio.tv.data.mediaserver.ServerPlaybackTarget(
                com.nuvio.tv.data.mediaserver.ServerItemRef(label, item),
                mediaSourceId = "ms-$item"
            )
        )
        val emby = serverStream("Emby · Home", "e1")
        val silo = serverStream("Silo · Den", "s1")

        val result = supplier.rankForPrefetch(
            listOf(AddonStreams("Emby · Home", null, listOf(emby)), AddonStreams("Silo · Den", null, listOf(silo))),
            "title", null, null, type = "movie", videoId = "tt1"
        )

        assertEquals(silo, result?.winner)
        assertEquals(listOf(silo, emby), result?.candidates)
        assertEquals(setOf("Silo · Den"), result?.snapshot?.preferredServerNames)
    }

    @Test fun `ASK and manual do not reach ranking inputs or call the server`() = runBlocking {
        val settings = mockk<PlayerSettingsDataStore>()
        val addons = mockk<AddonRepository>()
        val debrid = mockk<DebridSettingsDataStore>()
        val badges = mockk<StreamBadgePresentation>()
        val servers = mockk<com.nuvio.tv.data.mediaserver.ServerStreams>()
        val supplier = legacySupplier(settings, addons, debrid, badges, servers)
        val stream = Stream("Test", null, null, "https://example.invalid/media", null, null, null, null, null, "Test", null)
        val groups = listOf(AddonStreams("Test", null, listOf(stream)))
        for (configuration in listOf(
            PlayerSettings(preferredSessionLanguage = com.nuvio.tv.core.player.PlaybackLanguageChoice.DUBBED,
                streamAutoPlayMode = StreamAutoPlayMode.QUALITY_RANK),
            PlayerSettings(askPlaybackLanguage = true, streamAutoPlayMode = StreamAutoPlayMode.QUALITY_RANK),
            PlayerSettings(askPlaybackLanguage = false, streamAutoPlayMode = StreamAutoPlayMode.MANUAL)
        )) {
            every { settings.playerSettings } returns flowOf(configuration)
            assertNull(supplier.rankForPrefetch(groups, "tt1", null, null, type = "movie", videoId = "tt1"))
        }
        verify { listOf(addons, debrid, badges, servers) wasNot Called }
    }

}
