package com.nuvio.tv.core.stream

import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.DebridStreamPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

enum class SourcePrefetchPhase { SEARCHING, AWAITING_LANGUAGE, RANKED, READY, EMPTY, UNAVAILABLE, TIMED_OUT }

data class SourcePrefetchPriority(
    val mode: StreamAutoPlayMode,
    val preferences: DebridStreamPreferences?,
    val audioLanguage: String?,
    val subtitleLanguage: String?,
    val prefersCache: Boolean = false
)

data class SourcePrefetchSignal(
    val uiKey: String,
    val phase: SourcePrefetchPhase,
    val facts: DirectDebridStreamFilter.StreamFacts?,
    val badges: List<com.nuvio.tv.domain.model.StreamBadge> = emptyList(),
    val fileSizeBytes: Long? = null,
    val badgesHidden: Boolean = false,
    val priority: SourcePrefetchPriority? = null,
    val confirmedCache: Boolean = false
)

/** Readiness requires evidence from playback. Local ranking only classifies metadata. */
internal val SourcePrefetchSignal.showsReadyTick: Boolean
    get() = phase == SourcePrefetchPhase.READY

internal fun SourcePrefetchSignal.withFileSizeVisibility(visible: Boolean) =
    copy(fileSizeBytes = fileSizeBytes?.takeIf { visible && it > 0 })

/** The details-page switches: [showLine] off keeps only the phase sign, [showReleaseGroup] off drops the group chip. */
internal fun SourcePrefetchSignal?.withSourceLineVisibility(showLine: Boolean, showReleaseGroup: Boolean): SourcePrefetchSignal? {
    if (this == null) return null
    if (!showLine) return copy(facts = null, badges = emptyList(), fileSizeBytes = null, badgesHidden = true, priority = null)
    val facts = facts ?: return this
    return if (showReleaseGroup || facts.releaseGroup.isBlank()) this else copy(facts = facts.copy(releaseGroup = ""))
}

/** Owned by one details screen. A ticket belongs to one admitted request, even for A -> B -> A. */
internal class SourcePrefetchSignalStore {
    internal class Ticket(val key: String)

    private val state = kotlinx.coroutines.flow.MutableStateFlow<SourcePrefetchSignal?>(null)
    val signals: kotlinx.coroutines.flow.StateFlow<SourcePrefetchSignal?> = state
    private var current: Ticket? = null

    @Synchronized fun begin(key: String, phase: SourcePrefetchPhase, priority: SourcePrefetchPriority? = null): Ticket =
        Ticket(key).also {
            current = it
            state.value = SourcePrefetchSignal(key, phase, null, priority = priority)
        }

    @Synchronized fun clear() {
        current = null
        state.value = null
    }

    @Synchronized fun publish(ticket: Ticket, signal: SourcePrefetchSignal) {
        if (current === ticket && ticket.key == signal.uiKey && state.value?.phase == SourcePrefetchPhase.SEARCHING) {
            state.value = signal.copy(priority = signal.priority ?: state.value?.priority)
        }
    }

    suspend fun complete(
        ticket: Ticket,
        timeoutMs: Long,
        ownsRequest: () -> Boolean,
        result: suspend () -> SourcePrefetchSignal
    ) {
        fun terminal(phase: SourcePrefetchPhase) = SourcePrefetchSignal(ticket.key, phase, null)
        try {
            val signal = withTimeoutOrNull(timeoutMs) { result() } ?: terminal(SourcePrefetchPhase.TIMED_OUT)
            currentCoroutineContext().ensureActive()
            if (ownsRequest()) publish(ticket, signal)
        } catch (_: CancellationException) {
            if (ownsRequest()) publish(ticket, terminal(SourcePrefetchPhase.UNAVAILABLE))
            currentCoroutineContext().ensureActive()
        } catch (_: Exception) {
            if (ownsRequest()) publish(ticket, terminal(SourcePrefetchPhase.UNAVAILABLE))
        }
    }
}
