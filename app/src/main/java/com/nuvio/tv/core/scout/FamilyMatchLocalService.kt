package com.nuvio.tv.core.scout

import android.os.SystemClock
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.ratinglimit.RatingLimit
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.ProfileStoreLifetime
import com.nuvio.tv.data.local.FAMILY_CONSENT_STORE
import com.nuvio.tv.data.local.FamilyConsentStore
import com.nuvio.tv.data.local.FamilyConsentPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.tv.data.local.ProfileLockStateDataStore
import com.nuvio.tv.data.local.ScoutStore
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.ScoutRating
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FamilyMatchLocalService @Inject constructor(
    private val auth: AuthManager, private val profiles: ProfileManager,
    private val locks: ProfileLockStateDataStore, private val limits: RatingLimitGate,
    private val library: LibraryPreferences, private val watched: WatchedItemsPreferences,
    private val scout: ScoutStore,
    private val factory: ProfileDataStoreFactory
) {
    private val session = FamilyMatchSession()
    private val mutation = Mutex()
    @Volatile private var monitoringFailed = false
    internal data class Owner(val scope: FamilySessionScope, val participant: FamilyParticipant, val revision: Long)
    internal data class Result(val title: String, val matchCount: Int, val likeCount: Int)
    internal data class Batch(val results: List<Result>, val stamp: Long, val preference: FamilyConsentPreference)

    init {
        // This singleton is only requested by the disabled experimental UI.
        // Discard temporary publications on account, membership, PIN, rating-limit or lifecycle changes.
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            combine(auth.authState, profiles.profiles, locks.pinEnabled, limits.limits,
                profiles.profileHistoryGenerationChanges) { _, _, _, _, _ -> Unit }
                .catch { monitoringFailed = true; session.clear() }
                .collect { session.clear() }
        }
    }
    private fun ownerNow(): Owner? {
        if (monitoringFailed || !profiles.activeProfileReady.value || !auth.hasLiveSession()) return null
        val account = auth.currentUserId?.takeIf { it.isNotBlank() } ?: return null
        val p = profiles.activeProfile ?: return null
        val stable = p.serverProfileId?.takeIf { it.isNotBlank() } ?: return null
        return Owner(FamilySessionScope(account, profiles.profileHistoryGenerationChanges.value),
            FamilyParticipant(p.id, stable), profiles.profileSelectionRevision.value)
            .takeIf { profiles.activeProfileId.value == p.id && profiles.activeProfileReady.value }
    }
    private suspend fun eligible(owner: Owner): Set<FamilyParticipant> {
        if (ownerNow() != owner) return emptySet()
        val pins = locks.pinEnabled.first()
        val list = profiles.profiles.value
        val allowed = familyEligible(list.map { it.id to it.serverProfileId }, pins) { limits.limitFor(it) != null }
        return allowed.takeIf { ownerNow() == owner }.orEmpty()
    }
    internal suspend fun capture(): Owner? {
        val owner = ownerNow() ?: run { session.clear(); return null }
        val allowed = eligible(owner)
        session.retain(owner.scope, allowed, SystemClock.elapsedRealtime())
        return owner.takeIf { it.participant in allowed && ownerNow() == it }
    }
    private fun consentStore(owner: Owner): FamilyConsentStore? {
        if (ownerNow() != owner) return null
        val store = factory.get(owner.participant.slot, FAMILY_CONSENT_STORE) as? ProfileStoreLifetime ?: return null
        return FamilyConsentStore(store, ReplayHistoryOwner(owner.scope.account, owner.participant.stableId)) {
            ownerNow() == owner
        }
    }

    internal suspend fun readConsent(owner: Owner): FamilyConsentPreference? {
        if (!stillCurrent(owner)) return null
        val saved = consentStore(owner)?.read() ?: return null
        return saved.takeIf { stillCurrent(owner) }
    }

    internal suspend fun revoke(owner: Owner): Boolean = mutation.withLock {
        if (ownerNow() != owner) return@withLock false
        // Stop any publication first, even if persistence subsequently fails.
        session.revoke(owner.scope, owner.participant)
        val store = consentStore(owner) ?: return@withLock false
        val before = store.read()
        if (before.enabled) store.choose(before.revision, false)
        ownerNow() == owner
    }
    internal suspend fun stillCurrent(owner: Owner, stamp: Long? = null): Boolean {
        if (ownerNow() != owner) return false
        val allowed = eligible(owner)
        if (ownerNow() != owner) return false
        session.retain(owner.scope, allowed, SystemClock.elapsedRealtime())
        if (owner.participant !in allowed) return false
        if (stamp == null) return true
        // A stored preference alone never publishes anything.
        val enabled = try { consentStore(owner)?.read()?.enabled == true }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
        return enabled && ownerNow() == owner && session.stamp() == stamp
    }

    internal suspend fun publishAndCompare(owner: Owner, expected: FamilyConsentPreference): Batch? =
        mutation.withLock {
            // A failed or cancelled refresh must not leave an older share visible.
            if (ownerNow() != owner) return@withLock null
            session.revoke(owner.scope, owner.participant)
            var completed = false
            try {
                val batch = publishLocked(owner, expected)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                completed = batch != null
                batch
            } finally {
                if (!completed) session.revoke(owner.scope, owner.participant)
            }
        }

    private suspend fun publishLocked(owner: Owner, expected: FamilyConsentPreference): Batch? {
        if (!stillCurrent(owner)) return null
        val store = consentStore(owner) ?: return null
        val before = store.read()
        if (before != expected || !stillCurrent(owner)) return null
        // The button is an explicit own opt-in when disabled, or a refresh when enabled.
        val preference = if (before.enabled) before else store.choose(before.revision, true)
        if (!stillCurrent(owner)) return null
        val slot = owner.participant.slot
        // Read only the active profile's stores; all other data was expressly published.
        val saved = library.getAllItems(slot)
        if (!stillCurrent(owner)) return null
        val seen = watched.getAllItems(slot, watched.captureGeneration(slot))
        if (!stillCurrent(owner)) return null
        val ratings = scout.profileOf(slot).ratings.values
        val savedKeys = saved.mapNotNull { FamilyTitleKey.exact(it.id, it.type) }.toSet()
        val watchedKeys = seen.mapNotNull { FamilyTitleKey.exact(it.contentId, it.contentType) }.toSet()
        val likedKeys = ratings.filter { !it.imported && it.rating in setOf(ScoutRating.LIKE, ScoutRating.LOVE) }
            .mapNotNull { FamilyTitleKey.exact(it.title.id, it.title.type) }.toSet()
        val candidates = (savedKeys - watchedKeys) + likedKeys.intersect(watchedKeys)
        if (candidates.size > FamilyMatchSession.MAX_TITLES) return null
        // No metadata fetch. Only locally known family-safe titles, including in adult profiles.
        val allowed = candidates.filterTo(hashSetOf()) {
            limits.knownToFit(RatingLimit.PG, it.id, if (it.movie) "movie" else "series") == true
        }
        if (store.read() != preference) return null
        val eligible = eligible(owner)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (owner.participant !in eligible || ownerNow() != owner) return null
        val own = FamilyMatchInput(slot, true, savedKeys.intersect(allowed), watchedKeys.intersect(allowed), likedKeys.intersect(allowed))
        val now = SystemClock.elapsedRealtime()
        if (!session.publish(owner.scope, owner.participant, own, eligible, now, true)) return null
        val matches = session.matches(owner.scope, owner.participant, own, allowed, eligible, now)
        val stamp = session.stamp()
        val names = mutableMapOf<FamilyTitleKey, String>()
        saved.forEach { FamilyTitleKey.exact(it.id, it.type)?.let { key -> names[key] = it.name } }
        seen.forEach { FamilyTitleKey.exact(it.contentId, it.contentType)?.let { key -> names.putIfAbsent(key, it.title) } }
        val results = matches.mapNotNull { m -> names[m.title]?.takeIf(String::isNotBlank)?.let {
            Result(it, m.savedBy.size, m.likedBy.size)
        } }.take(50)
        return Batch(results, stamp, preference).takeIf { stillCurrent(owner, stamp) }
    }
}
