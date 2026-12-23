package com.nuvio.tv.data.simkl

import android.util.Log
import com.nuvio.tv.core.tracking.TRACKING_SCROBBLE_DIAGNOSTIC_TAG
import com.nuvio.tv.core.tracking.TrackingCapability
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingProvider
import com.nuvio.tv.core.tracking.TrackingProviderDescriptor
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.TrackingScrobbleAccount
import com.nuvio.tv.core.tracking.TrackingScrobbleOutcome
import com.nuvio.tv.core.tracking.TrackingScrobbler
import com.nuvio.tv.core.tracking.scrobbleDiagnosticSummary
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

@Singleton
class SimklTrackingScrobbler @Inject constructor(
    private val authRepository: SimklAuthRepository,
    private val syncRepository: SimklSyncRepository,
    private val mutationService: SimklMutationService
) : TrackingScrobbler {
    override val providerId = TrackingProviderId.SIMKL
    override val completesOnPause = true

    override suspend fun currentScrobbleAccount(): TrackingScrobbleAccount? =
        authRepository.currentScope().takeIf { authRepository.state.value.isAuthenticated }?.let {
            TrackingScrobbleAccount(it.profileId, it.generation)
        }

    override suspend fun scrobble(
        action: TrackingScrobbleAction,
        event: TrackingScrobbleEvent
    ): TrackingScrobbleOutcome {
        val owner = authRepository.currentScope()
        if (!event.belongsTo(TrackingScrobbleAccount(owner.profileId, owner.generation))) {
            return TrackingScrobbleOutcome.OWNER_CHANGED
        }
        val authenticated = authRepository.state.value.isAuthenticated
        Log.d(
            TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
            "simkl adapter received action=${action.wireValue} authenticated=$authenticated " +
                event.scrobbleDiagnosticSummary()
        )
        if (!authenticated) {
            Log.d(
                TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
                "simkl adapter skipped action=${action.wireValue} reason=not_authenticated"
            )
            return TrackingScrobbleOutcome.UNAVAILABLE
        }
        val (snapshot, entryIndex) = try {
            syncRepository.snapshotForAction(owner)
        } catch (error: SimklApiException) {
            if (error.errorCode == "auth_scope_changed") return TrackingScrobbleOutcome.OWNER_CHANGED
            throw error
        }
        val enrichedEvent = event.copy(
            media = snapshot
                .enrichMediaReferenceOfSameType(event.media, entryIndex)
                .resolveAnimeEpisodeForSimkl()
        )
        Log.d(
            TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
            "simkl adapter enriched action=${action.wireValue} ${enrichedEvent.scrobbleDiagnosticSummary()}"
        )
        if (!enrichedEvent.media.hasResolvableIdentity ||
            (enrichedEvent.media.kind != TrackingMediaKind.MOVIE && enrichedEvent.media.episode == null)
        ) {
            return TrackingScrobbleOutcome.IGNORED
        }
        val result = try {
            mutationService.scrobble(action, enrichedEvent, owner)
        } catch (error: SimklApiException) {
            return when {
                authRepository.currentScope() != owner || error.errorCode == "auth_scope_changed" ->
                    TrackingScrobbleOutcome.OWNER_CHANGED
                error.status == 401 || error.status == 403 -> TrackingScrobbleOutcome.UNAVAILABLE
                else -> throw error
            }
        }
        if (authRepository.currentScope() != owner) return TrackingScrobbleOutcome.OWNER_CHANGED
        val needsWatchedReceipt = action != TrackingScrobbleAction.START &&
            event.progressPercent >= completionPercent
        val outcome = when {
            result.alreadyWatched && needsWatchedReceipt -> TrackingScrobbleOutcome.ALREADY_CONFIRMED
            result.remoteOutcome == null -> TrackingScrobbleOutcome.IGNORED
            needsWatchedReceipt && result.remoteOutcome != SimklScrobbleOutcome.SCROBBLE ->
                TrackingScrobbleOutcome.IGNORED
            else -> TrackingScrobbleOutcome.CONFIRMED
        }
        if (action != TrackingScrobbleAction.START &&
            (outcome.isConfirmed || result.remoteOutcome == SimklScrobbleOutcome.PAUSE)
        ) {
            if (!syncRepository.commitScrobble(result, owner)) return TrackingScrobbleOutcome.OWNER_CHANGED
        }
        Log.d(
            TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
            "simkl adapter outcome=$outcome action=${action.wireValue} ${enrichedEvent.scrobbleDiagnosticSummary()}"
        )
        return outcome
    }
}

@Singleton
class SimklTrackingProvider @Inject constructor(
    authRepository: SimklAuthRepository,
    override val scrobbler: SimklTrackingScrobbler
) : TrackingProvider {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val descriptor = TrackingProviderDescriptor(
        id = TrackingProviderId.SIMKL,
        displayName = "Simkl",
        capabilities = setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.LIBRARY_READ,
            TrackingCapability.LIBRARY_WRITE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.PROGRESS_WRITE,
            TrackingCapability.SCROBBLE
        )
    )
    override val isAuthenticated = authRepository.state
        .map { state -> state.isAuthenticated }
        .stateIn(scope, SharingStarted.Eagerly, authRepository.state.value.isAuthenticated)
}
