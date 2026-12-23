package com.nuvio.tv.core.stream

import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.domain.model.DebridStreamAudioChannel
import com.nuvio.tv.domain.model.DebridStreamAudioTag
import com.nuvio.tv.domain.model.DebridStreamEncode
import com.nuvio.tv.domain.model.DebridStreamQuality
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.domain.model.StreamBadge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import com.nuvio.tv.ui.components.sourceBadgeLabel
import com.nuvio.tv.ui.components.sourceLanguageLabel
import org.junit.Assert.*
import org.junit.Test

class SourcePrefetchSignalTest {
    @Test fun `size setting hides known size and invalid sizes never display`() {
        val signal = SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 1024)
        assertEquals(1024L, signal.withFileSizeVisibility(true).fileSizeBytes)
        assertNull(signal.withFileSizeVisibility(false).fileSizeBytes)
        listOf(null, 0L, -1L).forEach { size -> assertNull(signal.copy(fileSizeBytes = size).withFileSizeVisibility(true).fileSizeBytes) }
    }

    @Test fun `line switch keeps the phase sign and the group switch drops only the chip`() {
        val facts = DirectDebridStreamFilter.StreamFacts(
            resolution = DebridStreamResolution.P2160,
            quality = DebridStreamQuality.BLURAY_REMUX,
            visualTags = listOf(DebridStreamVisualTag.DV),
            audioTags = listOf(DebridStreamAudioTag.TRUEHD, DebridStreamAudioTag.ATMOS),
            audioChannels = listOf(DebridStreamAudioChannel.CH_7_1),
            encode = DebridStreamEncode.HEVC,
            languages = emptyList(),
            subtitleLanguages = emptyList(),
            releaseGroup = "FraMeSToR",
            size = 1024,
            resolutionRank = 0,
            qualityRank = 0,
            visualRank = 0,
            audioRank = 0,
            channelRank = 0,
            encodeRank = 0,
            languageRank = 0,
            subtitleRank = 0,
            groupRank = 0
        )
        val fusion = listOf(StreamBadge(name = "4K"))
        val signal = SourcePrefetchSignal("a", SourcePrefetchPhase.READY, facts, fusion, fileSizeBytes = 1024)
        assertSame(signal, signal.withSourceLineVisibility(showLine = true, showReleaseGroup = true))
        listOf(true, false).forEach { group ->
            val ready = signal.withSourceLineVisibility(showLine = false, showReleaseGroup = group)
            assertEquals(SourcePrefetchSignal("a", SourcePrefetchPhase.READY, null, badgesHidden = true), ready)
        }
        val ranked = signal.copy(phase = SourcePrefetchPhase.RANKED).withSourceLineVisibility(false, true)
        assertEquals(SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, badgesHidden = true), ranked)
        val noGroup = signal.withSourceLineVisibility(showLine = true, showReleaseGroup = false)
        assertEquals("", noGroup?.facts?.releaseGroup)
        assertEquals(signal.copy(facts = facts.copy(releaseGroup = "")), noGroup)
        assertEquals(1024L, noGroup?.fileSizeBytes)
        assertFalse(noGroup!!.badgesHidden)
        val searching = SourcePrefetchSignal("a", SourcePrefetchPhase.SEARCHING, null)
        assertSame(searching, searching.withSourceLineVisibility(showLine = true, showReleaseGroup = false))
        assertEquals(searching.copy(badgesHidden = true), searching.withSourceLineVisibility(showLine = false, showReleaseGroup = false))
        val none: SourcePrefetchSignal? = null
        assertNull(none.withSourceLineVisibility(showLine = true, showReleaseGroup = true))
        assertNull(none.withSourceLineVisibility(showLine = false, showReleaseGroup = true))
    }

    @Test fun `ranked never shows the ready tick even with hidden badges`() {
        fun tick(phase: SourcePrefetchPhase, hidden: Boolean) =
            SourcePrefetchSignal("a", phase, null, badgesHidden = hidden).showsReadyTick
        assertFalse(tick(SourcePrefetchPhase.SEARCHING, hidden = false))
        assertFalse(tick(SourcePrefetchPhase.RANKED, hidden = false))
        assertTrue(tick(SourcePrefetchPhase.READY, hidden = false))
        assertFalse(tick(SourcePrefetchPhase.EMPTY, hidden = false))
        assertFalse(tick(SourcePrefetchPhase.SEARCHING, hidden = true))
        assertFalse(tick(SourcePrefetchPhase.RANKED, hidden = true))
        assertTrue(tick(SourcePrefetchPhase.READY, hidden = true))
        assertFalse(tick(SourcePrefetchPhase.EMPTY, hidden = true))
        val ranked = SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 1024)
        assertFalse(ranked.withSourceLineVisibility(showLine = false, showReleaseGroup = true)!!.showsReadyTick)
        assertFalse(ranked.withSourceLineVisibility(showLine = true, showReleaseGroup = true)!!.showsReadyTick)
    }

    @Test fun `new pick clears old size and late A results cannot replace a new visit to A`() {
        val store = SourcePrefetchSignalStore()
        val first = store.begin("a", SourcePrefetchPhase.SEARCHING)
        store.publish(first, SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 100))
        val second = store.begin("b", SourcePrefetchPhase.SEARCHING)
        assertNull(store.signals.value?.fileSizeBytes)
        store.publish(second, SourcePrefetchSignal("b", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 200))
        assertEquals(SourcePrefetchPhase.RANKED, store.signals.value?.phase)
        val third = store.begin("a", SourcePrefetchPhase.SEARCHING)
        store.publish(first, SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 100))
        assertNull(store.signals.value?.fileSizeBytes)
        store.publish(third, SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null, fileSizeBytes = 300))
        assertEquals(300L, store.signals.value?.fileSizeBytes)
        assertEquals(SourcePrefetchPhase.RANKED, store.signals.value?.phase)
    }

    @Test fun `visual timeout leaves the admitted metadata request alive`() = runTest {
        val store = SourcePrefetchSignalStore()
        val ticket = store.begin("episode", SourcePrefetchPhase.SEARCHING)
        val metadata = CompletableDeferred<SourcePrefetchSignal>()
        store.complete(ticket, timeoutMs = 100, ownsRequest = { true }) { metadata.await() }
        assertEquals(SourcePrefetchPhase.TIMED_OUT, store.signals.value?.phase)
        assertTrue(metadata.isActive)
        val late = SourcePrefetchSignal("episode", SourcePrefetchPhase.RANKED, null)
        metadata.complete(late)
        store.publish(ticket, late)
        assertEquals(SourcePrefetchPhase.TIMED_OUT, store.signals.value?.phase)
    }

    @Test fun `rank errors and cancelled metadata terminate the searching ticket`() = runTest {
        val store = SourcePrefetchSignalStore()
        val invalid = store.begin("a", SourcePrefetchPhase.SEARCHING)
        store.complete(invalid, 100, { true }) { error("synthetic rank failure") }
        assertEquals(SourcePrefetchPhase.UNAVAILABLE, store.signals.value?.phase)
        val cancelled = store.begin("a", SourcePrefetchPhase.SEARCHING)
        store.complete(cancelled, 100, { true }) { throw CancellationException() }
        assertEquals(SourcePrefetchPhase.UNAVAILABLE, store.signals.value?.phase)
    }

    @Test fun `language wait and clear reject old publications`() = runTest {
        val store = SourcePrefetchSignalStore()
        val old = store.begin("a", SourcePrefetchPhase.SEARCHING)
        store.begin("a", SourcePrefetchPhase.AWAITING_LANGUAGE)
        store.publish(old, SourcePrefetchSignal("a", SourcePrefetchPhase.RANKED, null))
        assertEquals(SourcePrefetchPhase.AWAITING_LANGUAGE, store.signals.value?.phase)
        store.clear()
        assertNull(store.signals.value)
    }


    @Test fun languageRegionsArePreservedAndBadgeUrlsAreNotDisplayed() {
        assertEquals("PT", sourceLanguageLabel("pt"))
        assertEquals("PT-BR", sourceLanguageLabel("pt-BR"))
        assertEquals("PT-PT", sourceLanguageLabel("pt-PT"))
        assertNull(sourceBadgeLabel("https://example.invalid/private"))
        assertEquals("Dolby Vision", sourceBadgeLabel("Dolby Vision"))
        assertNull(sourceBadgeLabel("Cached"))
        assertEquals("Cached", sourceBadgeLabel("Cached", confirmedCache = true))
    }

    @Test fun configuredPrioritySurvivesTerminalStateWithoutInventingWinner() = runTest {
        val store = SourcePrefetchSignalStore()
        val priority = SourcePrefetchPriority(com.nuvio.tv.data.local.StreamAutoPlayMode.QUALITY_RANK,
            com.nuvio.tv.domain.model.DebridStreamPreferences(), "pt-BR", "pt-BR", true)
        val ticket = store.begin("a", SourcePrefetchPhase.SEARCHING, priority)
        assertEquals(priority, store.signals.value?.priority)
        store.complete(ticket, 100, { true }) { SourcePrefetchSignal("a", SourcePrefetchPhase.EMPTY, null) }
        assertEquals(priority, store.signals.value?.priority)
        assertNull(store.signals.value?.facts)
        assertEquals(false, store.signals.value?.confirmedCache)
    }
}
