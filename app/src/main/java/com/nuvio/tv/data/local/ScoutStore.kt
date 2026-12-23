package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.backup.DrivePortableSettings
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.scout.sync.ImportChange
import com.nuvio.tv.core.scout.sync.OutAction
import com.nuvio.tv.domain.model.CollectionWatchedFilter
import com.nuvio.tv.domain.model.ScoutAskTarget
import com.nuvio.tv.domain.model.ScoutDiscoveryHistory
import com.squareup.moshi.Moshi
import com.nuvio.tv.domain.model.ScoutProfile
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.domain.model.ScoutRatingEntry
import com.nuvio.tv.domain.model.ScoutSettings
import com.nuvio.tv.domain.model.ScoutTitle
import com.nuvio.tv.domain.model.decodeScoutRating
import com.nuvio.tv.domain.model.encodeScoutRating
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private const val FEATURE = "scout"
private const val RATING_PREFIX = "rating:"
private const val OUT_PREFIX = "out:"
private const val SENT_PREFIX = "sent:"
private const val PULLED_PREFIX = "pulled:"
private const val OUT_FIELD = '\u001F'

internal data class ScoutCompanionDetails(val relation: String?, val ageBand: String?, val wasOffered: Boolean)

@Singleton
class ScoutStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    private val ratingsEnabled = booleanPreferencesKey("ratings_enabled")
    private val askAfterFilm = booleanPreferencesKey("ask_after_film")
    private val pickedRow = booleanPreferencesKey("picked_row")
    private val genreRows = booleanPreferencesKey("genre_rows")
    private val becauseRow = booleanPreferencesKey("because_row")
    private val gemsRow = booleanPreferencesKey("gems_row")
    private val tilesRow = booleanPreferencesKey("tiles_row_chosen")
    private val mosaicOrder = stringPreferencesKey("mosaic_theme_order_v1")
    internal val cinemaPresence = com.nuvio.tv.core.scout.ScoutCinemaPresence()
    private val cinemaPrivateFeature = "scout_cinema_private"
    private val cinemaAttendance = stringPreferencesKey("cinema_last_attendance_v1")
    private val cinemaOnboarding = booleanPreferencesKey("cinema_onboarding_seen_v1")
    private val cinemaRelation = stringPreferencesKey("cinema_relation_v1")
    private val cinemaAgeBand = stringPreferencesKey("cinema_age_band_v1")
    private val cinemaGenre = stringPreferencesKey("cinema_favorite_genre_v1")
    private val showWatched = booleanPreferencesKey("show_watched")
    private val showInMenu = booleanPreferencesKey("show_in_menu")
    private val listEmojis = booleanPreferencesKey("list_emojis")
    private val leaveOutGenres = stringSetPreferencesKey("leave_out_genres")
    private val leaveOutLanguages = stringSetPreferencesKey("leave_out_languages")
    private val asked = stringSetPreferencesKey("asked")
    private val savedSlices = stringPreferencesKey("saved_slices")
    private val discovery = stringPreferencesKey("discovery_history_v1")
    private val discoveryAdapter = Moshi.Builder().build().adapter(ScoutDiscoveryHistory::class.java)
    private val tasteRow = stringPreferencesKey("taste_row")
    private val sendToTrackers = booleanPreferencesKey("send_to_trackers")
    private val useTrackerRatings = booleanPreferencesKey("use_tracker_ratings")
    private val dismissed = stringSetPreferencesKey("import_dismissed")

    private val _pendingAsk = MutableStateFlow<ScoutAskTarget?>(null)
    val pendingAsk: StateFlow<ScoutAskTarget?> = _pendingAsk.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val profile: Flow<ScoutProfile> = profileManager.activeProfileId.flatMapLatest { id ->
        factory.get(id, FEATURE).data.map { readProfile(id, it) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    fun observeDiscovery(profileId: Int): Flow<ScoutDiscoveryHistory> =
        factory.get(profileId, FEATURE).data.map { decodeDiscovery(it[discovery]) }.distinctUntilChanged()

    internal suspend fun updateDiscovery(
        profileId: Int,
        update: (ScoutDiscoveryHistory) -> ScoutDiscoveryHistory
    ) {
        factory.get(profileId, FEATURE).edit { prefs ->
            prefs[discovery] = discoveryAdapter.toJson(update(decodeDiscovery(prefs[discovery])))
        }
    }

    private fun decodeDiscovery(raw: String?): ScoutDiscoveryHistory =
        raw?.let { runCatching { discoveryAdapter.fromJson(it) }.getOrNull() } ?: ScoutDiscoveryHistory()

    internal suspend fun recordCinemaAttendance(
        ticket: com.nuvio.tv.core.scout.CinemaPresenceTicket,
        selected: Set<Int>,
        guestPresent: Boolean,
        isCurrent: () -> Boolean
    ) {
        factory.get(ticket.owner.profileId, cinemaPrivateFeature).edit { values ->
            if (!isCurrent()) return@edit
            val present = ticket.companions.map { it.first }.filter { it in selected && it != ticket.owner.profileId }
            val guest = guestPresent && ticket.guest
            if (present.isNotEmpty() || guest) {
                values[cinemaAttendance] = listOf(ticket.contentId, present.joinToString(","), guest.toString()).joinToString("|")
            }
        }
    }

    internal suspend fun readCinemaCompanion(profileId: Int): ScoutCompanionDetails {
        val values = factory.get(profileId, cinemaPrivateFeature).data.first()
        return ScoutCompanionDetails(values[cinemaRelation], values[cinemaAgeBand], values[cinemaOnboarding] == true)
    }

    internal suspend fun skipCinemaOnboarding(profileId: Int, isCurrent: () -> Boolean) {
        factory.get(profileId, cinemaPrivateFeature).edit { values ->
            if (isCurrent()) values[cinemaOnboarding] = true
        }
    }

    internal suspend fun saveCinemaCompanion(
        profileId: Int, relation: String?, ageBand: String?, isCurrent: () -> Boolean
    ) {
        factory.get(profileId, cinemaPrivateFeature).edit { values ->
            if (!isCurrent()) return@edit
            values[cinemaOnboarding] = true
            if (relation == null) values.remove(cinemaRelation) else values[cinemaRelation] = relation
            if (ageBand == null) values.remove(cinemaAgeBand) else values[cinemaAgeBand] = ageBand
        }
    }

    internal fun observeDriveSettings(profileId: Int): Flow<DrivePortableSettings> =
        factory.get(profileId, FEATURE).data.map { it.driveSnapshot() }.distinctUntilChanged()

    internal suspend fun applyDriveSettings(
        profileId: Int,
        expected: DrivePortableSettings,
        replacement: DrivePortableSettings,
        isCurrent: () -> Boolean
    ): Boolean {
        var applied = false
        factory.get(profileId, FEATURE).edit { prefs ->
            if (!isCurrent() || prefs.driveSnapshot() != expected) return@edit
            if (replacement.favoriteGenre == null) prefs.remove(cinemaGenre)
            else prefs[cinemaGenre] = replacement.favoriteGenre.toString()
            prefs[showInMenu] = replacement.scoutInMenu
            prefs[listEmojis] = replacement.scoutListEmojis
            prefs[showWatched] = replacement.scoutShowWatched
            applied = true
        }
        return applied
    }

    private fun Preferences.driveSnapshot() = DrivePortableSettings(
        this[cinemaGenre]?.toIntOrNull()?.takeIf { it == 18 || it == 28 || it == 35 },
        this[showInMenu] ?: true,
        this[listEmojis] ?: false,
        this[showWatched] ?: true
    )

    internal fun observeCinemaGenre(profileId: Int): Flow<Int?> =
        factory.get(profileId, FEATURE).data.map { it[cinemaGenre]?.toIntOrNull() }.distinctUntilChanged()

    internal suspend fun saveCinemaGenre(profileId: Int, genre: Int?, isCurrent: () -> Boolean) {
        factory.get(profileId, FEATURE).edit { prefs ->
            if (!isCurrent()) return@edit
            if (genre == null) prefs.remove(cinemaGenre)
            else prefs[cinemaGenre] = genre.toString()
        }
    }

    fun observeShowInMenu(profileId: Int): Flow<Boolean> =
        factory.get(profileId, FEATURE).data.map { it[showInMenu] ?: true }.distinctUntilChanged()

    fun observeShowWatched(profileId: Int): Flow<Boolean> =
        factory.get(profileId, FEATURE).data.map { it[showWatched] ?: true }.distinctUntilChanged()

    suspend fun setShowWatched(profileId: Int, enabled: Boolean) {
        factory.get(profileId, FEATURE).edit { it[showWatched] = enabled }
    }

    // Standalone theme presentation is separate from global Scout settings
    // and from the same theme saved as a destination in CollectionsDataStore.
    private fun themeWatchKey(sliceId: String) = stringPreferencesKey("theme_watch_filter_v1:$sliceId")

    internal fun observeThemeWatchFilters(profileId: Int): Flow<Map<String, CollectionWatchedFilter>> =
        factory.get(profileId, FEATURE).data.map { prefs ->
            prefs.asMap().entries.mapNotNull { (key, value) ->
                val prefix = "theme_watch_filter_v1:"
                if (!key.name.startsWith(prefix)) return@mapNotNull null
                val id = key.name.removePrefix(prefix)
                if (!com.nuvio.tv.core.scout.ScoutSlices.supportsWatchFilter(id)) return@mapNotNull null
                val filter = CollectionWatchedFilter.entries.firstOrNull { it.name == value } ?: return@mapNotNull null
                id to filter
            }.toMap()
        }.distinctUntilChanged()

    internal fun observeThemeWatchFilter(profileId: Int, sliceId: String): Flow<CollectionWatchedFilter?> {
        require(com.nuvio.tv.core.scout.ScoutSlices.supportsWatchFilter(sliceId))
        return factory.get(profileId, FEATURE).data.map { prefs ->
            CollectionWatchedFilter.entries.firstOrNull { it.name == prefs[themeWatchKey(sliceId)] }
        }.distinctUntilChanged()
    }

    internal suspend fun setThemeWatchFilter(
        owner: com.nuvio.tv.core.scout.ScoutSelection, sliceId: String,
        expected: CollectionWatchedFilter?, replacement: CollectionWatchedFilter?, stillCurrent: () -> Boolean = { true }
    ): Boolean {
        if (!stillCurrent() || !mosaicOwnerCurrent(owner) || !com.nuvio.tv.core.scout.ScoutSlices.supportsWatchFilter(sliceId)) return false
        var applied = false
        factory.get(owner.profileId, FEATURE).edit { prefs ->
            if (!stillCurrent() || !mosaicOwnerCurrent(owner)) return@edit
            val key = themeWatchKey(sliceId)
            val current = CollectionWatchedFilter.entries.firstOrNull { it.name == prefs[key] }
            if (current != expected) return@edit
            if (replacement == null) prefs.remove(key) else {
                // Bound the local override store, preserving existing entries and allowing reset.
                if (prefs[key] == null && prefs.asMap().keys.count { it.name.startsWith("theme_watch_filter_v1:") } >= 1024)
                    return@edit
                prefs[key] = replacement.name
            }
            check(stillCurrent() && mosaicOwnerCurrent(owner)) { "Scout theme owner changed" }
            applied = true
        }
        return applied
    }

    internal fun askOwnerCurrent(target: ScoutAskTarget): Boolean {
        val id = target.ownerProfileId ?: return false
        val revision = target.ownerRevision ?: return false
        return mosaicOwnerCurrent(com.nuvio.tv.core.scout.ScoutSelection(id,revision))
    }

    fun offerAsk(target: ScoutAskTarget) {
        // The producer owns the completed playback. Never rebind it to a newly selected profile.
        if (askOwnerCurrent(target)) _pendingAsk.value = target
    }

    fun clearAsk() { _pendingAsk.value = null }
    internal fun clearAsk(target: ScoutAskTarget): Boolean = _pendingAsk.compareAndSet(target,null)

    internal suspend fun answerOwnedAsk(target: ScoutAskTarget, rating: ScoutRating?, now: Long = System.currentTimeMillis()): Boolean {
        val id = target.ownerProfileId ?: return false
        if (!askOwnerCurrent(target)) return false
        var committed = false
        factory.get(id, FEATURE).edit { prefs ->
            if (!askOwnerCurrent(target) ||
                !com.nuvio.tv.domain.model.scoutShouldAsk(readProfile(id,prefs),target)) return@edit
            prefs[asked] = (prefs[asked] ?: emptySet()) + target.askKey
            if (rating != null) {
                prefs[stringPreferencesKey(RATING_PREFIX + target.title.id)] = encodeScoutRating(ScoutRatingEntry(target.title,rating,now))
                if (prefs[sendToTrackers] == true)
                    prefs[stringPreferencesKey(OUT_PREFIX + target.title.id)] = encodeOut(target.title,rating,now)
            }
            check(askOwnerCurrent(target)) { "Scout feedback owner changed" }
            committed = true
        }
        return committed
    }

    /** A thumb pressed in Arc. With sending on, the same write queues it for the trackers. */
    private fun applyRating(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        title: ScoutTitle, rating: ScoutRating?, now: Long
    ) {
        val key = stringPreferencesKey(RATING_PREFIX + title.id)
        if (rating == null) {
            prefs.remove(key)
            prefs[dismissed] = (prefs[dismissed] ?: emptySet()) + title.id
        } else {
            prefs[key] = encodeScoutRating(ScoutRatingEntry(title, rating, now))
        }
        if (prefs[sendToTrackers] == true)
            prefs[stringPreferencesKey(OUT_PREFIX + title.id)] = encodeOut(title, rating, now)
    }

    suspend fun setRating(title: ScoutTitle, rating: ScoutRating?, now: Long = System.currentTimeMillis()) {
        if (title.id.isBlank()) return
        factory.get(profileManager.activeProfileId.value, FEATURE).edit {
            applyRating(it, title, rating, now)
        }
    }

    internal suspend fun toggleSignatureLike(
        title: ScoutTitle, profileId: Int, revision: Long, generation: Long, expected: ScoutRating?
    ): Boolean = profileManager.selectionMutex.withLock {
        fun current() = profileManager.activeProfileReady.value &&
            profileManager.activeProfileId.value == profileId &&
            profileManager.profileSelectionRevision.value == revision &&
            profileManager.profileHistoryGenerationChanges.value == generation
        if (!current() || profileManager.savedActiveProfileId() != profileId ||
            title.id.isBlank() || (expected != null && expected != ScoutRating.LIKE)) return@withLock false
        var changed = false
        factory.get(profileId, FEATURE).edit { prefs ->
            if (!current() || prefs[ratingsEnabled] == false) return@edit
            val raw = prefs[stringPreferencesKey(RATING_PREFIX + title.id)]
            val existing = raw?.let { decodeScoutRating(title.id, it) }
            if ((raw != null && existing == null) || existing?.imported == true ||
                existing?.rating != expected) return@edit
            applyRating(prefs, title, if (expected == null) ScoutRating.LIKE else null, System.currentTimeMillis())
            changed = true
        }
        changed && current()
    }

    /** Applies a tracker's thumbs in one write; the plan is made against what is stored at that moment. */
    suspend fun applyImport(
        profileId: Int,
        plan: (profile: ScoutProfile, pending: Set<String>, sent: Map<String, Double>) -> List<ImportChange>
    ): Int {
        var count = 0
        factory.get(profileId, FEATURE).edit { prefs ->
            val profile = readProfile(profileId, prefs)
            val pending = prefs.asMap().keys.filter { it.name.startsWith(OUT_PREFIX) }.map { it.name.removePrefix(OUT_PREFIX) }.toSet()
            val changes = plan(profile, pending, sentValues(prefs))
            changes.forEach { change ->
                val key = stringPreferencesKey(RATING_PREFIX + change.contentId)
                if (change.entry == null) prefs.remove(key) else prefs[key] = encodeScoutRating(change.entry)
            }
            count = changes.size
        }
        return count
    }

    /** Thumbs waiting for the trackers, by title id. */
    suspend fun outbox(profileId: Int): Map<String, ScoutOutItem> =
        factory.get(profileId, FEATURE).data.first().asMap().mapNotNull { (key, value) ->
            if (!key.name.startsWith(OUT_PREFIX) || value !is String) return@mapNotNull null
            val id = key.name.removePrefix(OUT_PREFIX)
            decodeOut(id, value)?.let { id to it }
        }.toMap()

    fun outboxSize(profileId: Int): Flow<Int> = factory.get(profileId, FEATURE).data
        .map { prefs -> prefs.asMap().keys.count { it.name.startsWith(OUT_PREFIX) } }

    /** What Arc last sent one tracker, by title id. */
    suspend fun sent(profileId: Int, provider: String): Map<String, Double> =
        sentValues(factory.get(profileId, FEATURE).data.first())
            .filterKeys { it.startsWith("$provider:") }
            .mapKeys { it.key.removePrefix("$provider:") }

    /**
     * Records one tracker's outcome for a title: the value now remembered as sent (null forgets it) and the
     * tracker as done. The queued action goes once every tracker in [required] is done, and only if no newer
     * press replaced it meanwhile.
     */
    suspend fun finishOut(profileId: Int, id: String, stamp: Long, provider: String, sentValue: Double?, required: Set<String>) {
        factory.get(profileId, FEATURE).edit { prefs ->
            val sentKey = stringPreferencesKey("$SENT_PREFIX$provider:$id")
            val outKey = stringPreferencesKey(OUT_PREFIX + id)
            val item = prefs[outKey]?.let { decodeOut(id, it) }
            if (item != null && item.action.stamp != stamp) return@edit
            if (sentValue == null) prefs.remove(sentKey) else prefs[sentKey] = sentValue.toString()
            if (item == null) return@edit
            val done = item.done + provider
            if (done.containsAll(required)) prefs.remove(outKey) else prefs[outKey] = encodeOut(item.copy(done = done))
        }
    }

    /** Drops a queued action nobody can take any more, such as one for a title with no tracker id. */
    suspend fun dropOut(profileId: Int, id: String, stamp: Long) {
        factory.get(profileId, FEATURE).edit { prefs ->
            val outKey = stringPreferencesKey(OUT_PREFIX + id)
            if (prefs[outKey]?.let { decodeOut(id, it) }?.action?.stamp == stamp) prefs.remove(outKey)
        }
    }

    suspend fun lastPulled(profileId: Int, provider: String): Long =
        factory.get(profileId, FEATURE).data.first()[stringPreferencesKey(PULLED_PREFIX + provider)]?.toLongOrNull() ?: 0L

    suspend fun markPulled(profileId: Int, provider: String, at: Long) {
        factory.get(profileId, FEATURE).edit { it[stringPreferencesKey(PULLED_PREFIX + provider)] = at.toString() }
    }

    private fun sentValues(prefs: Preferences): Map<String, Double> = prefs.asMap().mapNotNull { (key, value) ->
        if (!key.name.startsWith(SENT_PREFIX) || value !is String) return@mapNotNull null
        value.toDoubleOrNull()?.let { key.name.removePrefix(SENT_PREFIX) to it }
    }.toMap()

    private fun encodeOut(title: ScoutTitle, rating: ScoutRating?, now: Long) =
        encodeOut(ScoutOutItem(title, OutAction(rating, now), emptySet()))

    private fun encodeOut(item: ScoutOutItem): String = listOf(
        item.action.rating?.name.orEmpty(), item.action.stamp.toString(), item.title.type, item.title.name, item.done.joinToString(",")
    ).joinToString(OUT_FIELD.toString())

    private fun decodeOut(id: String, raw: String): ScoutOutItem? {
        val parts = raw.split(OUT_FIELD)
        if (parts.size < 5) return null
        val rating = if (parts[0].isBlank()) null else runCatching { ScoutRating.valueOf(parts[0]) }.getOrNull() ?: return null
        return ScoutOutItem(
            ScoutTitle(id, parts[2], parts[3]),
            OutAction(rating, parts[1].toLongOrNull() ?: 0L),
            parts[4].split(",").filter(String::isNotBlank).toSet()
        )
    }

    suspend fun clearRatings() {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit { prefs ->
            prefs.asMap().keys.filter { it.name.startsWith(RATING_PREFIX) }.forEach { prefs.remove(it) }
            prefs.remove(asked)
            prefs.asMap().keys.filter { it.name.startsWith(OUT_PREFIX) }.forEach { prefs.remove(it) }
        }
    }

    suspend fun update(transform: (ScoutSettings) -> ScoutSettings) {
        factory.get(profileManager.activeProfileId.value, FEATURE).edit {
            val next = transform(readSettings(it))
            it[ratingsEnabled] = next.ratingsEnabled
            it[askAfterFilm] = next.askAfterFilm
            it[pickedRow] = next.pickedRow
            it[genreRows] = next.genreRows
            it[becauseRow] = next.becauseRow
            it[gemsRow] = next.gemsRow
            it[tilesRow] = next.tilesRow
            it[leaveOutGenres] = next.leaveOutGenres.map(Int::toString).toSet()
            it[leaveOutLanguages] = next.leaveOutLanguages
            it[savedSlices] = next.savedSlices.joinToString(",")
            it[tasteRow] = next.tasteRow
            it[sendToTrackers] = next.sendToTrackers
            it[useTrackerRatings] = next.useTrackerRatings
            it[listEmojis] = next.listEmojis
            it[showInMenu] = next.showInMenu
        }
    }

    internal suspend fun openMosaicDraft(owner: com.nuvio.tv.core.scout.ScoutSelection): com.nuvio.tv.core.scout.ScoutMosaicDraft {
        check(mosaicOwnerCurrent(owner))
        val settings = readSettings(factory.get(owner.profileId, FEATURE).data.first())
        check(mosaicOwnerCurrent(owner))
        return com.nuvio.tv.core.scout.scoutMosaicDraft(owner, settings.mosaicThemeIds)
    }

    private fun mosaicOwnerCurrent(owner: com.nuvio.tv.core.scout.ScoutSelection): Boolean =
        profileManager.activeProfileReady.value && profileManager.activeProfileId.value == owner.profileId &&
            profileManager.profileSelectionRevision.value == owner.revision

    internal suspend fun saveMosaicDraft(draft: com.nuvio.tv.core.scout.ScoutMosaicDraft, reset: Boolean = false,
        stillCurrent: () -> Boolean = { true }): Boolean {
        val owner = draft.owner
        check(stillCurrent() && mosaicOwnerCurrent(owner))
        check(com.nuvio.tv.core.scout.ScoutMosaicOrder.accepted(draft.ids))
        var saved = false
        factory.get(owner.profileId, FEATURE).edit { prefs ->
            check(stillCurrent() && mosaicOwnerCurrent(owner))
            check(readSettings(prefs).mosaicThemeIds == draft.baseline) { "Mosaic changed" }
            if (reset) prefs.remove(mosaicOrder) else prefs[mosaicOrder] = draft.ids.joinToString(",")
            check(stillCurrent() && mosaicOwnerCurrent(owner))
            saved = true
        }
        return saved
    }

    suspend fun current(): ScoutProfile = profileOf(profileManager.activeProfileId.value)

    suspend fun profileOf(profileId: Int): ScoutProfile = readProfile(profileId, factory.get(profileId, FEATURE).data.first())

    internal fun readSettings(p: Preferences) = ScoutSettings(
        ratingsEnabled = p[ratingsEnabled] ?: true,
        askAfterFilm = p[askAfterFilm] ?: true,
        pickedRow = p[pickedRow] ?: true,
        genreRows = p[genreRows] ?: p[pickedRow] ?: true,
        becauseRow = p[becauseRow] ?: true,
        gemsRow = p[gemsRow] ?: true,
        tilesRow = p[tilesRow] ?: false,
        leaveOutGenres = p[leaveOutGenres].orEmpty().mapNotNull(String::toIntOrNull).toSet(),
        leaveOutLanguages = p[leaveOutLanguages].orEmpty(),
        savedSlices = p[savedSlices].orEmpty().split(",").filter(String::isNotBlank),
        tasteRow = p[tasteRow] ?: "titles",
        sendToTrackers = p[sendToTrackers] ?: false,
        useTrackerRatings = p[useTrackerRatings] ?: true,
        listEmojis = p[listEmojis] ?: false,
        showInMenu = p[showInMenu] ?: true,
        mosaicThemeIds = p[mosaicOrder]?.split(",")?.filter(String::isNotBlank)
    )

    private fun readProfile(profileId: Int, p: Preferences): ScoutProfile {
        val ratings = p.asMap().entries.mapNotNull { (key, value) ->
            if (!key.name.startsWith(RATING_PREFIX) || value !is String) return@mapNotNull null
            val id = key.name.removePrefix(RATING_PREFIX)
            decodeScoutRating(id, value)?.let { id to it }
        }.toMap()
        return ScoutProfile(profileId, readSettings(p), ratings, p[asked].orEmpty(), p[dismissed].orEmpty())
    }
}

data class ScoutOutItem(val title: ScoutTitle, val action: OutAction, val done: Set<String>)
