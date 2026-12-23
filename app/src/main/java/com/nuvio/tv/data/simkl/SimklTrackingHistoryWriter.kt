package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingHistoryWriter
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingProviderId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SimklTrackingHistoryWriter @Inject constructor(
    private val service: SimklMutationService,
    private val syncRepository: SimklSyncRepository
) : TrackingHistoryWriter {
    override val providerId = TrackingProviderId.SIMKL

    override suspend fun addToHistory(
        profileId: Int,
        items: Collection<TrackingHistoryItem>
    ): TrackingMutationResult {
        val owner = syncRepository.requireActionOwner(profileId)
        // A mark without episode coordinates describes a whole series, and Simkl answers such a mark by
        // marking every episode of the show watched. Only films may travel without coordinates; the
        // episodes of a whole-series action are reported one by one by the caller anyway.
        val pushableItems = items.filterNot(TrackingHistoryItem::isWholeSeriesMark)
        if (pushableItems.isEmpty()) return TrackingMutationResult(0)
        val (snapshot, entryIndex) = syncRepository.snapshotForAction(owner)
        return service.addToHistory(
            pushableItems.map { item ->
                val enriched = snapshot.enrichMediaReferenceOfSameType(item.media, entryIndex)
                item.copy(media = enriched.resolveAnimeEpisodeForSimkl())
            },
            owner
        )
    }

    override suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>
    ): TrackingMutationResult {
        val owner = syncRepository.requireActionOwner(profileId)
        val (snapshot, entryIndex) = syncRepository.snapshotForAction(owner)
        return service.removeFromHistory(
            items.map { ref ->
                snapshot.enrichMediaReferenceOfSameType(ref, entryIndex).resolveAnimeEpisodeForSimkl()
            },
            owner
        )
    }
}
