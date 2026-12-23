package com.nuvio.tv.data.simkl

import android.util.Log
import com.nuvio.tv.core.tracking.TRACKING_SCROBBLE_DIAGNOSTIC_TAG
import com.nuvio.tv.core.tracking.TrackingHistoryItem
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingMutationResult
import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.scrobbleDiagnosticSummary
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json

@Singleton
class SimklMutationService internal constructor(
    private val client: SimklApiClient,
    private val authRepository: SimklAuthRepository?,
    private val onMutationCommitted: suspend (SimklMutationReceipt) -> Unit
) {
    internal constructor(
        client: SimklApiClient,
        onMutationCommitted: suspend (SimklMutationReceipt) -> Unit = {}
    ) : this(client, null, onMutationCommitted)

    @Inject
    constructor(
        client: SimklApiClient,
        authRepository: SimklAuthRepository,
        syncRepository: SimklSyncRepository
    ) : this(
        client,
        authRepository,
        { receipt ->
            val owner = requireNotNull(receipt.owner)
            if (!syncRepository.commitMutation(receipt, owner)) throw simklScopeChanged()
            if (receipt.requiresReconciliation) {
                syncRepository.refreshAsync(TrackingRefreshIntent.INVALIDATED, owner)
            }
        }
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    suspend fun moveToList(
        items: Collection<TrackingMediaReference>,
        destination: TrackingListStatus,
        owner: SimklAuthScope? = authRepository?.currentScope()
    ): TrackingMutationResult {
        val candidates = items.validated()
        if (candidates.isEmpty()) return TrackingMutationResult(attemptedCount = 0)
        val response = client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/add-to-list",
                body = buildSimklListMutationBody(candidates, destination, json),
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            ),
            expectedAuthScope = owner
        )
        val receipt = response.toListMutationReceipt(candidates, json).copy(owner = owner)
        return commitReceipt(receipt)
    }

    suspend fun removeFromList(
        items: Collection<TrackingMediaReference>,
        owner: SimklAuthScope? = authRepository?.currentScope()
    ): TrackingMutationResult = removeFromHistory(items, owner)

    suspend fun addToHistory(
        items: Collection<TrackingHistoryItem>,
        owner: SimklAuthScope? = authRepository?.currentScope()
    ): TrackingMutationResult {
        val candidates = items.toList().also { historyItems ->
            require(historyItems.all { item -> item.media.hasResolvableIdentity }) {
                "Simkl mutation requires a media ID or title for every item"
            }
        }
        if (candidates.isEmpty()) return TrackingMutationResult(attemptedCount = 0)
        val response = client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/history",
                body = buildSimklHistoryMutationBody(candidates, json),
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            ),
            expectedAuthScope = owner
        )
        val receipt = response.toHistoryMutationReceipt(candidates, json).copy(owner = owner)
        return commitReceipt(receipt)
    }

    suspend fun removeFromHistory(
        items: Collection<TrackingMediaReference>,
        owner: SimklAuthScope? = authRepository?.currentScope()
    ): TrackingMutationResult {
        val candidates = items.validated()
        if (candidates.isEmpty()) return TrackingMutationResult(attemptedCount = 0)
        val response = client.execute(
            SimklApiRequest(
                method = SimklHttpMethod.POST,
                path = "/sync/history/remove",
                body = buildSimklHistoryRemovalBody(candidates, json),
                retryPolicy = SimklRetryPolicy.SYNC_WRITE
            ),
            expectedAuthScope = owner
        )
        val receipt = response.toHistoryRemovalReceipt(candidates, json).copy(owner = owner)
        return commitReceipt(receipt)
    }

    internal suspend fun scrobble(
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent,
        owner: SimklAuthScope? = authRepository?.currentScope()
    ): SimklScrobbleResult {
        require(event.media.hasResolvableIdentity) { "Simkl scrobble requires a media ID or title" }
        require(event.media.kind == TrackingMediaKind.MOVIE || event.media.episode != null) {
            "Simkl series scrobble requires an episode"
        }
        Log.d(
            TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
            "simkl mutation request action=${action.wireValue} ${event.scrobbleDiagnosticSummary()}"
        )
        val response = try {
            client.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.POST,
                    path = "/scrobble/${action.wireValue}",
                    body = buildSimklScrobbleBody(event, json),
                    retryPolicy = SimklRetryPolicy.NEVER,
                    scrobbleStopConflictIsSuccess = action == TrackingScrobbleAction.STOP
                ),
                expectedAuthScope = owner
            )
        } catch (error: Throwable) {
            Log.e(
                TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
                "simkl mutation failed action=${action.wireValue} " +
                    "error=${error.javaClass.simpleName}:${error.message} ${event.scrobbleDiagnosticSummary()}",
                error
            )
            throw error
        }
        Log.d(
            TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
            "simkl mutation response action=${action.wireValue} status=${response.status} " +
                "softSuccess=${response.isSoftSuccess} ${event.scrobbleDiagnosticSummary()}"
        )
        return response.toSimklScrobbleResult(action, event, json)
    }

    private suspend fun commitReceipt(receipt: SimklMutationReceipt): TrackingMutationResult {
        val owner = receipt.owner
        if (owner != null && authRepository?.isCurrent(owner) == false) throw simklScopeChanged()
        onMutationCommitted(receipt)
        if (owner != null && authRepository?.isCurrent(owner) == false) throw simklScopeChanged()
        return receipt.result
    }

    private fun Collection<TrackingMediaReference>.validated(): List<TrackingMediaReference> =
        toList().also { candidates ->
            require(candidates.all(TrackingMediaReference::hasResolvableIdentity)) {
                "Simkl mutation requires a media ID or title for every item"
            }
        }
}
