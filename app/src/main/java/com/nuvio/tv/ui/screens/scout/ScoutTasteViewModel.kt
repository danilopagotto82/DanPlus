package com.nuvio.tv.ui.screens.scout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.scout.ScoutEngine
import com.nuvio.tv.core.scout.ScoutTasteProgress
import com.nuvio.tv.core.scout.ScoutTasteRepository
import com.nuvio.tv.core.scout.ScoutTasteSummary
import com.nuvio.tv.core.scout.scoutGenreLeaveOutIds
import com.nuvio.tv.core.scout.scoutNudge
import com.nuvio.tv.core.scout.scoutTasteSummary
import com.nuvio.tv.data.local.ScoutStore
import com.nuvio.tv.domain.model.ScoutPick
import com.nuvio.tv.domain.model.ScoutProfile
import com.nuvio.tv.domain.model.ScoutRating
import com.nuvio.tv.domain.model.ScoutTitle
import com.nuvio.tv.domain.model.WatchedItem
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.scout.ScoutSelection
import com.nuvio.tv.core.scout.scoutSelection
import com.nuvio.tv.core.scout.scoutSelections
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import com.nuvio.tv.core.scout.scoutWatchCounts
import com.nuvio.tv.core.scout.scoutWatchScore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val SHAPING_TITLES = 12
private const val RECENT_TITLES = 20

/** A title that counts most towards the picks, shown with the thumb it was given. */
data class ScoutShapingTitle(val id: String, val type: String, val name: String, val poster: String?, val rating: ScoutRating?, val backdrop: String? = null)

fun scoutShapingTitles(watched: List<WatchedItem>, profile: ScoutProfile, backdrops: Map<String, String> = emptyMap(), lookedUp: Map<String, String> = emptyMap()): List<ScoutShapingTitle> {
    class Ranked(val id: String, val tv: Boolean, val name: String, val poster: String?, val at: Long, val score: Double)
    val watches = scoutWatchCounts(watched)
    val seen = watched.filter { it.contentId.isNotBlank() }.groupBy { it.contentId }.map { (id, items) ->
        val newest = items.maxBy { it.watchedAt }
        Ranked(id, newest.contentType.trim().lowercase() != "movie", newest.title, items.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) }, newest.watchedAt, scoutWatchScore(profile.rating(id), watches.getValue(id)))
    }
    val ratedOnly = profile.ratings.values.filter { it.title.id !in watches }.map {
        Ranked(it.title.id, it.title.type.trim().lowercase() != "movie", it.title.name, null, it.ratedAt, scoutWatchScore(it.rating, 1))
    }
    return (seen + ratedOnly)
        .filter { it.score > 0 }
        .sortedWith(compareByDescending<Ranked> { it.score }.thenByDescending { it.at })
        .mapNotNull { title ->
            val poster = listOf(profile.ratings[title.id]?.title?.poster, title.poster,
                lookedUp[title.id], backdrops[title.id]).firstOrNull { !it.isNullOrBlank() }
            ScoutShapingTitle(title.id, if (title.tv) "series" else "movie", title.name, poster, profile.rating(title.id), backdrops[title.id])
        }
        .take(SHAPING_TITLES)
}

data class ScoutTasteState(
    val profile: ScoutProfile = ScoutProfile(),
    val summary: ScoutTasteSummary = ScoutTasteSummary(),
    val done: Int = 0,
    val total: Int = 0,
    val titlesUsed: Int = 0,
    val inventoryTotal: Int = 0,
    val watchedCount: Int = 0,
    val shaping: List<ScoutShapingTitle> = emptyList(),
    val nudge: ScoutPick? = null,
    val evidence: Map<String, List<ScoutShapingTitle>> = emptyMap(),
    val selectionRevision: Long = -1L
) {
    val working: Boolean get() = done < total
    val thumbs: Int get() = profile.ratings.size
    val loved: Int get() = profile.ratings.values.count { it.rating == ScoutRating.LOVE }
    val liked: Int get() = profile.ratings.values.count { it.rating == ScoutRating.LIKE }
    val notForMe: Int get() = profile.ratings.values.count { it.rating == ScoutRating.NOT_FOR_ME }
}

/** Map the evidence used by the local taste charts to typed, unambiguous personal titles. */
internal fun signatureTasteEvidence(watched: List<WatchedItem>, profile: ScoutProfile,
    metadata: List<com.nuvio.tv.core.scout.ScoutTasteTitle>, recentIds: Set<String>,
    summary: ScoutTasteSummary): Map<String, List<ScoutShapingTitle>> {
    fun type(raw: String): String? = when (raw.trim().lowercase()) {
        "movie" -> "movie"
        "series", "tv" -> "series"
        else -> null
    }
    val watchedRows = watched.mapNotNull { row -> type(row.contentType)?.let {
        ScoutShapingTitle(row.contentId, it, row.title, row.poster, profile.rating(row.contentId))
    } }
    val ratedRows = profile.ratings.values.mapNotNull { row -> type(row.title.type)?.let {
        ScoutShapingTitle(row.title.id, it, row.title.name, row.title.poster, row.rating)
    } }
    val identities = (watchedRows + ratedRows).filter { it.id.isNotBlank() }.groupBy { it.id }
    val wanted = com.nuvio.tv.core.scout.scoutHistoryTargets(watched, profile.ratings.values).map { it.first }.toSet()
    val result = linkedMapOf<String, MutableList<ScoutShapingTitle>>()
    val recent = metadata.filter { it.contentId in recentIds }.take(RECENT_TITLES).map { it.contentId }.toSet()
    metadata.groupBy { it.contentId }.forEach { (id, rows) ->
        val meta = rows.singleOrNull() ?: return@forEach
        val personal = identities[id].orEmpty()
        if (id !in wanted || personal.map { it.type }.distinct().size != 1) return@forEach
        val title = personal.first().copy(
            name = meta.name?.takeIf(String::isNotBlank) ?: personal.first().name,
            poster = meta.poster?.takeIf(String::isNotBlank) ?: personal.mapNotNull { it.poster?.takeIf(String::isNotBlank) }.distinct().singleOrNull())
        fun add(key: String) { result.getOrPut(key) { mutableListOf() }.add(title) }
        if (com.nuvio.tv.core.scout.scoutTasteWeight(profile.rating(id)) > 0) {
            meta.genres.distinct().forEach { add("genre:$it") }
            meta.decade?.let { add("decade:$it") }
            meta.countries.distinct().forEach { add("country:$it") }
        }
        if (id in recent && (summary.latelyGenre?.let { it in meta.genres } == true ||
                summary.latelyCountry?.let { it in meta.countries } == true)) add("lately")
    }
    return result.mapValues { (_, rows) -> rows.toList() }
}

@HiltViewModel
class ScoutTasteViewModel @Inject constructor(
    private val store: ScoutStore,
    private val engine: ScoutEngine,
    private val taste: ScoutTasteRepository,
    private val profiles: ProfileManager
) : ViewModel() {
    private data class History(
        val owner: ScoutSelection,
        val items: List<WatchedItem>,
        val progress: ScoutTasteProgress = ScoutTasteProgress(emptyList(), 0, 0)
    )

    private val history = MutableStateFlow<History?>(null)
    private val skipped = MutableStateFlow<Pair<ScoutSelection, Set<String>>?>(null)

    val state: StateFlow<ScoutTasteState> = combine(store.profile, engine.pool, history, skipped, profiles.scoutSelections()) { profile, pool, history, skipped, owner ->
        if (profile.profileId != owner.profileId || profiles.scoutSelection() != owner) return@combine ScoutTasteState()
        val current = history?.takeIf { it.owner == owner } ?: History(owner, emptyList())
        val items = current.items
        val p = current.progress
        val skip = skipped?.takeIf { it.first == owner }?.second.orEmpty()
        val distinct = items.filter { it.contentId.isNotBlank() }.sortedByDescending { it.watchedAt }
            .distinctBy { it.contentId to (it.contentType.trim().lowercase() != "movie") }
        val recent = distinct.take(RECENT_TITLES).map { it.contentId }.toSet()
        val summary = scoutTasteSummary(p.titles, profile.ratings, recent, scoutWatchCounts(items))
        ScoutTasteState(
            profile = profile,
            summary = summary,
            evidence = signatureTasteEvidence(items, profile, p.titles, recent, summary),
            selectionRevision = owner.revision,
            done = p.done,
            total = p.total,
            titlesUsed = p.titles.size,
            inventoryTotal = p.inventoryTotal,
            watchedCount = distinct.size,
            shaping = scoutShapingTitles(items, profile, p.titles.mapNotNull { title -> title.backdrop?.let { title.contentId to it } }.toMap(), p.titles.mapNotNull { title -> title.poster?.let { title.contentId to it } }.toMap()),
            nudge = scoutNudge(pool?.takeIf { it.scope == engine.scopeFor(owner) }?.pool, profile, skip)
        )
    }.flowOn(Dispatchers.Default).conflate().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ScoutTasteState())

    init {
        viewModelScope.launch { engine.refreshIfDue() }
        viewModelScope.launch {
            profiles.scoutSelections().collectLatest { owner ->
                val items = taste.watched(owner)
                if (owner != profiles.scoutSelection()) return@collectLatest
                history.value = History(owner, items)
                taste.load(owner, items) { progress ->
                    if (owner == profiles.scoutSelection()) history.value = History(owner, items, progress)
                }
            }
        }
    }

    internal fun canOpenTasteSnapshot(shown: ScoutTasteState): Boolean {
        val owner = profiles.scoutSelection()
        return shown.profile.profileId == owner.profileId && shown.selectionRevision == owner.revision &&
            profiles.activeProfileReady.value && state.value === shown
    }

    fun rate(pick: ScoutPick, rating: ScoutRating) {
        viewModelScope.launch { store.setRating(pick.toTitle(), rating) }
    }

    fun setRating(title: ScoutTitle, rating: ScoutRating?) {
        viewModelScope.launch { store.setRating(title, rating) }
    }

    fun showRow(row: String) {
        viewModelScope.launch { store.update { it.copy(tasteRow = row) } }
    }

    fun skip(pick: ScoutPick) {
        val owner = profiles.scoutSelection()
        skipped.value = owner to (skipped.value?.takeIf { it.first == owner }?.second.orEmpty() + pick.key)
    }

    fun leaveOut(genre: Int) {
        viewModelScope.launch {
            store.update { it.copy(leaveOutGenres = it.leaveOutGenres + scoutGenreLeaveOutIds(genre)) }
        }
    }

    fun startFresh() {
        viewModelScope.launch {
            store.clearRatings()
            skipped.value = null
            engine.reset()
            engine.refreshIfDue()
        }
    }

    private fun ScoutPick.toTitle() = ScoutTitle("tmdb:$tmdbId", if (tv) "series" else "movie", name, poster)
}
