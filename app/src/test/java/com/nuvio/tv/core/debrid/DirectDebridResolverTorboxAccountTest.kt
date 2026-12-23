package com.nuvio.tv.core.debrid

import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.CinemaCacheOwner
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class DirectDebridResolverTorboxAccountTest {
    private val link = DirectDebridResolveResult.Success("https://cdn.example/file.mkv", "file.mkv", 20L)
    private val torbox = mockk<TorboxDirectDebridResolver> {
        coEvery { resolve(any(), any(), any(), "Aa") } returns link
    }
    private val torboxCopies = mockk<ThumbnailCopyDebrid>()

    @Test
    fun `an account-only lookup adds nothing to TorBox when the title is not in the list`() = runTest {
        coEvery { torboxCopies.inTorboxList(any<Stream>(), any<DebridSettings>()) } returns false

        val result = resolver().resolve(stream(), season = 1, episode = 2, mayAddToAccount = false)

        assertEquals(DirectDebridResolveResult.NotCached, result)
        coVerify(exactly = 0) { torbox.resolve(any(), any(), any(), "Aa") }
    }

    @Test
    fun `an account-only lookup adds nothing to TorBox when the list cannot be read`() = runTest {
        coEvery { torboxCopies.inTorboxList(any<Stream>(), any<DebridSettings>()) } returns null

        val result = resolver().resolve(stream(), season = 1, episode = 2, mayAddToAccount = false)

        assertEquals(DirectDebridResolveResult.NotCached, result)
        coVerify(exactly = 0) { torbox.resolve(any(), any(), any(), "Aa") }
    }

    @Test
    fun `an account-only lookup uses a title already in the TorBox list`() = runTest {
        coEvery { torboxCopies.inTorboxList(any<Stream>(), any<DebridSettings>()) } returns true

        val result = resolver().resolve(stream(), season = 1, episode = 2, mayAddToAccount = false)

        assertEquals(link, result)
        coVerify(exactly = 1) { torbox.resolve(any(), 1, 2, "Aa") }
    }

    @Test
    fun `a plain torrent sent to TorBox follows the same rule`() = runTest {
        coEvery { torboxCopies.inTorboxList(any<Stream>(), any<DebridSettings>()) } returns false

        val result = resolver().resolve(plainTorrent(), season = 1, episode = 2, mayAddToAccount = false)

        assertEquals(DirectDebridResolveResult.NotCached, result)
        coVerify(exactly = 0) { torbox.resolve(any(), any(), any(), "Aa") }
    }

    @Test
    fun `a play lookup goes to TorBox without reading the list`() = runTest {
        val result = resolver().resolve(stream(), season = 1, episode = 2)

        assertEquals(link, result)
        coVerify(exactly = 1) { torbox.resolve(any(), 1, 2, "Aa") }
        coVerify(exactly = 0) { torboxCopies.inTorboxList(any<Stream>(), any<DebridSettings>()) }
    }

    @Test
    fun `last cancelled consumer cancels the preparation`() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            coEvery { torbox.resolve(any(), any(), any(), "Aa") } coAnswers {
                try {
                    started.complete(Unit)
                    CompletableDeferred<DirectDebridResolveResult>().await()
                } finally {
                    finished.complete(Unit)
                }
            }
            val resolver = resolver()
            val caller = async { resolver.resolve(stream(), 1, 2) }
            started.await()
            caller.cancelAndJoin()
            finished.await()
        }
    }

    @Test
    fun `another consumer can finish after the first cancels`() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val result = CompletableDeferred<DirectDebridResolveResult>()
            coEvery { torbox.resolve(any(), any(), any(), "Aa") } coAnswers {
                started.complete(Unit)
                result.await()
            }
            val resolver = resolver()
            val first = async { resolver.resolve(stream(), 1, 2) }
            started.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { resolver.resolve(stream(), 1, 2) }
            first.cancelAndJoin()
            result.complete(link)
            assertEquals(link, second.await())
            coVerify(exactly = 1) { torbox.resolve(any(), 1, 2, "Aa") }
        }
    }

    @Test
    fun `cache identity preserves field boundaries`() {
        assertEquals(directDebridCacheIdentity(listOf("a|b", "c")), directDebridCacheIdentity(listOf("a|b", "c")))
        org.junit.Assert.assertNotEquals(directDebridCacheIdentity(listOf("a|b", "c")), directDebridCacheIdentity(listOf("a", "b|c")))
        org.junit.Assert.assertNotEquals(directDebridCacheIdentity(listOf("a", "")), directDebridCacheIdentity(listOf("a")))
    }

    @Test
    fun `Cinema cache lookup is account scoped file exact and makes no provider request`() = runTest {
        val candidate = stream().let { it.copy(clientResolve = it.clientResolve!!.copy(infoHash = "a".repeat(40), fileIdx = 2)) }
        val resolver = resolver()
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true })
        assertEquals(link, resolver.resolve(candidate, 1, 2))
        val hit = resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true }
        assertEquals(link.url, hit?.getStreamUrl())
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 2) { true })
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { false })
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 3, 1) { true })
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate.copy(fileIdx = 3), 1, 2, 1) { true })
        coVerify(exactly = 1) { torbox.resolve(any(), any(), any(), "Aa") }
    }

    @Test
    fun `credential captured before provider remains the cache identity after switch`() = runTest {
        val settings = kotlinx.coroutines.flow.MutableStateFlow(DebridSettings(enabled = true, torboxApiKey = "Aa"))
        coEvery { torbox.resolve(any(), any(), any(), "Aa") } coAnswers {
            settings.value = DebridSettings(enabled = true, torboxApiKey = "BB")
            link
        }
        val candidate = stream().let { it.copy(clientResolve = it.clientResolve!!.copy(infoHash = "a".repeat(40), fileIdx = 2)) }
        val resolver = resolver(settings)
        assertEquals(DirectDebridResolveResult.Stale, resolver.resolve(candidate, 1, 2))
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 2) { true })
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true })
        // Legacy account cache is still keyed to the credential captured before the provider call.
        settings.value = DebridSettings(enabled = true, torboxApiKey = "Aa")
        assertEquals(link.url, resolver.cachedPlayableStream(candidate, 1, 2)?.getStreamUrl())
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true })
        coVerify(exactly = 1) { torbox.resolve(any(), 1, 2, "Aa") }
    }

    @Test
    fun `Cinema cache refuses same account in another profile and old selection revision`() = runTest {
        val candidate = stream().let { it.copy(clientResolve = it.clientResolve!!.copy(infoHash = "a".repeat(40), fileIdx = 2)) }
        val owner = kotlinx.coroutines.flow.MutableStateFlow(CinemaCacheOwner(1, 1, "one", 0))
        val resolver = resolver(owner = owner, sameAccount = true)
        assertEquals(link, resolver.resolve(candidate, 1, 2))
        assertEquals(link.url, resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true }?.getStreamUrl())
        owner.value = CinemaCacheOwner(2, 2, "two", 0)
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 2) { true })
        owner.value = CinemaCacheOwner(1, 3, "one", 0)
        org.junit.Assert.assertNull(resolver.cachedCinemaPlayableStream(candidate, 1, 2, 1) { true })
        coVerify(exactly = 1) { torbox.resolve(any(), any(), any(), "Aa") }
    }

    private fun resolver(settings: kotlinx.coroutines.flow.Flow<DebridSettings> = flowOf(DebridSettings(enabled = true, torboxApiKey = "Aa")),
        owner: kotlinx.coroutines.flow.MutableStateFlow<CinemaCacheOwner> = kotlinx.coroutines.flow.MutableStateFlow(CinemaCacheOwner(1, 1, "one", 0)),
        sameAccount: Boolean = false): DirectDebridResolver {
        val dataStore = mockk<DebridSettingsDataStore>()
        every { dataStore.settings } returns settings
        every { dataStore.captureCinemaCacheOwner() } answers { owner.value }
        every { dataStore.cinemaCacheOwnerCurrent(any()) } answers { firstArg<CinemaCacheOwner>() == owner.value }
        every { dataStore.settingsForProfile(1) } returns flowOf(DebridSettings(enabled = true, torboxApiKey = "Aa"))
        every { dataStore.settingsForProfile(2) } returns flowOf(DebridSettings(enabled = true, torboxApiKey = if (sameAccount) "Aa" else "BB"))
        val linkStore = mockk<ResolvedLinkStore>(relaxed = true)
        coEvery { linkStore.get(any()) } returns null
        return DirectDebridResolver(
            dataStore,
            torbox,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            linkStore,
            mockk(relaxed = true),
            torboxCopies
        )
    }

    private fun stream(): Stream = plainTorrent().copy(
        infoHash = null,
        addonName = DebridProviders.instantName(DebridProviders.TORBOX_ID),
        clientResolve = StreamClientResolve(
            type = "debrid",
            infoHash = "abcdef",
            fileIdx = null,
            magnetUri = "magnet:?xt=urn:btih:abcdef",
            sources = null,
            torrentName = "Torrent",
            filename = "file.mkv",
            mediaType = "series",
            mediaId = "tt1:1:2",
            mediaOnlyId = "tt1",
            title = "Title",
            season = 1,
            episode = 2,
            service = DebridProviders.TORBOX_ID,
            serviceIndex = 0,
            serviceExtension = null,
            isCached = true
        )
    )

    private fun plainTorrent(): Stream = Stream(
        name = "Torrent",
        title = "Title",
        description = null,
        url = null,
        ytId = null,
        infoHash = "abcdef",
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Add-on",
        addonLogo = null
    )
}
