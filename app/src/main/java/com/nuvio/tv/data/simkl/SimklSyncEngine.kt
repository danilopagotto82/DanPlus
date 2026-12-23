package com.nuvio.tv.data.simkl

import javax.inject.Inject

class SimklSyncEngine internal constructor(
    private val remote: SimklSyncRemote,
    private val nowEpochMs: () -> Long
) {
    @Inject
    constructor(remote: SimklSyncRemote) : this(remote, System::currentTimeMillis)

    suspend fun synchronize(
        current: SimklSyncSnapshot,
        owner: SimklAuthScope? = null,
        isOwnerCurrent: () -> Boolean = { true }
    ): SimklSyncSnapshot {
        if (!current.isInitialized) return initialSync(owner, isOwnerCurrent)

        val activities = fetchForOwner(isOwnerCurrent) { remote.fetchActivities(owner) }
        if (activities.all == current.watermark) {
            return current.copy(
                activities = activities,
                lastCheckedAtEpochMs = nowEpochMs()
            )
        }
        if (current.watermark == null) return initialSync(owner, isOwnerCurrent)

        var entries = current.entries
        if (hasAllItemsActivityChanged(current.activities, activities)) {
            val delta = fetchForOwner(isOwnerCurrent) {
                remote.fetchAllItems(SimklAllItemsRequest.Changes(current.watermark), owner)
            }
            entries = mergeSimklDelta(entries, delta)
        }
        if (hasRemovalActivityChanged(current.activities, activities)) {
            entries = reconcileRemovedSimklEntries(
                entries,
                fetchForOwner(isOwnerCurrent) { remote.fetchAllItems(SimklAllItemsRequest.CurrentIds, owner) }
            )
        }
        val playback = if (hasPlaybackActivityChanged(current.activities, activities)) {
            fetchForOwner(isOwnerCurrent) { remote.fetchPlayback(owner) }
        } else {
            current.playback
        }
        val now = nowEpochMs()
        return current.copy(
            watermark = activities.all,
            activities = activities,
            entries = entries,
            playback = playback,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now
        ).reconcileWatchedPlayback()
    }

    private suspend fun initialSync(
        owner: SimklAuthScope?,
        isOwnerCurrent: () -> Boolean
    ): SimklSyncSnapshot {
        val entries = buildList {
            SimklMediaType.entries.forEach { type ->
                val response = fetchForOwner(isOwnerCurrent) {
                    remote.fetchAllItems(SimklAllItemsRequest.Bootstrap(type), owner)
                }
                addAll(response.entriesFor(type))
            }
        }
        val playback = fetchForOwner(isOwnerCurrent) { remote.fetchPlayback(owner) }
        val activities = fetchForOwner(isOwnerCurrent) { remote.fetchActivities(owner) }
        val now = nowEpochMs()
        return SimklSyncSnapshot(
            isInitialized = true,
            watermark = activities.all,
            activities = activities,
            entries = entries.distinctBy(SimklLibraryEntry::stableKey),
            playback = playback,
            lastSyncedAtEpochMs = now,
            lastCheckedAtEpochMs = now
        ).reconcileWatchedPlayback()
    }

    private suspend fun <T> fetchForOwner(isOwnerCurrent: () -> Boolean, fetch: suspend () -> T): T {
        requireCurrentOwner(isOwnerCurrent)
        val result = fetch()
        requireCurrentOwner(isOwnerCurrent)
        return result
    }

    private fun requireCurrentOwner(isOwnerCurrent: () -> Boolean) {
        if (!isOwnerCurrent()) {
            throw SimklApiException(409, "auth_scope_changed", "Simkl authentication scope changed")
        }
    }
}

fun mergeSimklDelta(
    current: List<SimklLibraryEntry>,
    delta: SimklAllItemsResponse
): List<SimklLibraryEntry> {
    val merged = current.mapNotNull { entry -> entry.stableKey()?.let { key -> key to entry } }
        .toMap()
        .toMutableMap()
    val deltaEntries = mutableListOf<SimklLibraryEntry>()
    delta.presentTypes().forEach { type ->
        delta.entriesFor(type).forEach { entry ->
            entry.stableKey()?.let { key -> merged[key] = entry }
            deltaEntries += entry
        }
    }
    deltaEntries.forEach { deltaEntry ->
        val deltaMedia = deltaEntry.media ?: return@forEach
        merged.entries.removeIf { (key, existing) ->
            key != deltaEntry.stableKey() &&
                existing.mediaType == deltaEntry.mediaType &&
                existing.media?.matchesTarget(deltaMedia) == true
        }
    }
    return merged.values.sortedWith(simklEntryComparator)
}

fun reconcileRemovedSimklEntries(
    current: List<SimklLibraryEntry>,
    authoritative: SimklAllItemsResponse
): List<SimklLibraryEntry> {
    val allowedKeys = SimklMediaType.entries.flatMapTo(mutableSetOf()) { type ->
        authoritative.entriesFor(type).mapNotNull(SimklLibraryEntry::stableKey)
    }
    return current.filter { entry -> entry.stableKey() in allowedKeys }
        .sortedWith(simklEntryComparator)
}

private fun hasAllItemsActivityChanged(previous: SimklActivities?, current: SimklActivities): Boolean {
    if (previous == null) return true
    return SimklMediaType.entries.any { type ->
        current.domain(type).hasAllItemsActivityChangedFrom(previous.domain(type))
    }
}

private fun SimklActivityDomain.hasAllItemsActivityChangedFrom(previous: SimklActivityDomain): Boolean =
    ratedAt != previous.ratedAt ||
        plantowatch != previous.plantowatch ||
        watching != previous.watching ||
        completed != previous.completed ||
        hold != previous.hold ||
        dropped != previous.dropped

private fun hasRemovalActivityChanged(previous: SimklActivities?, current: SimklActivities): Boolean =
    previous == null ||
    SimklMediaType.entries.any { type ->
        previous.domain(type).removedFromList != current.domain(type).removedFromList
    }

private fun hasPlaybackActivityChanged(previous: SimklActivities?, current: SimklActivities): Boolean =
    previous == null ||
    SimklMediaType.entries.any { type ->
        previous.domain(type).playback != current.domain(type).playback
    }

private val simklEntryComparator = compareBy<SimklLibraryEntry>(
    { entry -> entry.mediaType.ordinal },
    { entry -> entry.media?.title.orEmpty().lowercase() },
    { entry -> entry.stableKey().orEmpty() }
)
