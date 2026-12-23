package com.nuvio.tv.core.scout

import com.nuvio.tv.domain.model.WatchedItem

/** Bind a history snapshot to the selection and identity that authorized its read. */
internal data class ProfileHistoryOwner(val id: Int, val revision: Long, val generation: Long, val stableId: String?)

internal fun profileHistoryOwner(id: Int, revision: Long, generation: Long, ready: Boolean,
    identities: List<Pair<Int,String?>>): ProfileHistoryOwner? {
    if (!ready || id <= 0) return null
    val identity = identities.singleOrNull { it.first == id } ?: return null
    val stable = identity.second
    if (stable != null && (stable.isBlank() || identities.count { it.second == stable } != 1)) return null
    return ProfileHistoryOwner(id,revision,generation,stable)
}

/** A bounded page of an immutable local history snapshot, not a replay log. */
internal class ProfileHistoryIndex(items: List<WatchedItem>) {
    data class Title(val id: String, val movie: Boolean, val name: String, val lastWatched: Long, val episodeCount: Int, val poster: String? = null)
    private val entries = items.filter { it.contentId.isNotBlank() && it.watchedAt > 0 }
        .mapNotNull { item ->
            val movie = when (item.contentType.trim().lowercase()) {
                "movie" -> true
                "series", "tv" -> false
                else -> return@mapNotNull null
            }
            (item.contentId to movie) to item
        }.groupBy({ it.first }, { it.second }).map { (key, group) ->
            val latest = group.minWithOrNull(compareByDescending<WatchedItem> { it.watchedAt }.thenBy { it.title })!!
            val count = if (key.second) 0 else group.filter { it.season != null && it.episode != null }
                .map { it.season to it.episode }.distinct().size
            Title(key.first, key.second, latest.title, latest.watchedAt, count,
                latest.poster?.takeIf { it.isNotBlank() } ?: group.sortedByDescending { it.watchedAt }
                    .firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) })
        }.sortedWith(compareByDescending<Title> { it.lastWatched }.thenBy { it.id }.thenBy { it.movie })
    internal fun titles() = entries.toList()
    val total: Int get() = entries.size
    val movies: Int = entries.count { it.movie }
    val series: Int get() = total - movies
    fun page(offset: Int, limit: Int = 40): List<Title> {
        require(offset >= 0 && limit in 1..100)
        val start = offset.coerceAtMost(entries.size)
        val end = start + limit.coerceAtMost(entries.size - start)
        return entries.subList(start, end).toList()
    }
}

/** Domain contract for explicitly observed replay events. No legacy watched row is a replay event.
 * The storage/producer must resolve this durable identity and enforce lifecycle authorization.
 * This index neither persists events nor grants access to a profile.
 */
internal data class ReplayHistoryOwner(val accountOrInstallationId: String, val stableProfileId: String) {
    internal fun valid() = accountOrInstallationId.isNotBlank() && stableProfileId.isNotBlank()
}

internal data class ReplayHistoryEvent(
    val eventId: java.util.UUID,
    val owner: ReplayHistoryOwner,
    val contentId: String,
    val movie: Boolean,
    val season: Int?,
    val episode: Int?,
    val completedAtMs: Long
) {
    internal fun valid() = owner.valid() && contentId.isNotBlank() && completedAtMs > 0 &&
        if (movie) season == null && episode == null
        else season != null && season >= 0 && episode != null && episode > 0
}

/** Immutable projection of genuine completion events, not a playback detector.
 * Identical retries are idempotent; conflicting IDs and mixed owners fail closed.
 * Pagination never imposes a total-event cap or silently discards older events.
 */
internal class ReplayHistoryIndex private constructor(
    private val events: List<ReplayHistoryEvent>,
    private val verifiedCounts: Map<ItemKey, Int>? = null
) {
    data class ItemKey(val contentId: String, val movie: Boolean, val season: Int?, val episode: Int?)
    data class Summary(val movieSessions: Int, val episodeSessions: Int, val repeatedSessions: Int)
    // Reuse the counts verified by the storage snapshot when available.
    private val counts: Map<ItemKey, Int> by lazy {
        verifiedCounts ?: countItems(events)
    }
    val summary: Summary by lazy {
        val movies = counts.entries.sumOf { if (it.key.movie) it.value else 0 }
        Summary(movies, events.size - movies, events.size - counts.size)
    }
    fun sessionsFor(event: ReplayHistoryEvent): Int = counts[itemKey(event)] ?: 0
    val total: Int get() = events.size
    fun page(offset: Int, limit: Int = 40): List<ReplayHistoryEvent> {
        require(offset >= 0 && limit in 1..100)
        val start = offset.coerceAtMost(events.size)
        return events.subList(start, start + limit.coerceAtMost(events.size - start)).toList()
    }

    companion object {
        // Storage validation must not sort the entire history for every append or merge.
        internal fun validatedEvents(owner: ReplayHistoryOwner,
            events: Iterable<ReplayHistoryEvent>): Map<java.util.UUID, ReplayHistoryEvent>? {
            if (!owner.valid()) return null
            val unique = linkedMapOf<java.util.UUID, ReplayHistoryEvent>()
            for (event in events) {
                if (!event.valid() || event.owner != owner) return null
                val previous = unique.putIfAbsent(event.eventId, event)
                if (previous != null && previous != event) return null
            }
            return unique
        }

        internal fun itemKey(e: ReplayHistoryEvent) = ItemKey(e.contentId, e.movie, e.season, e.episode)
        internal fun countItems(events: Collection<ReplayHistoryEvent>): Map<ItemKey, Int> =
            events.groupingBy(::itemKey).eachCount()

        // Only the storage reader calls this after exact owner/record validation
        // and derives the counts from that same immutable event snapshot.
        internal fun fromValidated(events: Map<java.util.UUID, ReplayHistoryEvent>,
            counts: Map<ItemKey, Int>): ReplayHistoryIndex {
            check(counts.values.all { it > 0 } && counts.values.sumOf { it.toLong() } == events.size.toLong())
            return ReplayHistoryIndex(events.values.sortedWith(
                compareByDescending<ReplayHistoryEvent> { it.completedAtMs }.thenBy { it.eventId }),
                counts.toMap())
        }

        fun create(owner: ReplayHistoryOwner, events: Iterable<ReplayHistoryEvent>): ReplayHistoryIndex? {
            val unique = validatedEvents(owner, events) ?: return null
            return ReplayHistoryIndex(unique.values.sortedWith(
                compareByDescending<ReplayHistoryEvent> { it.completedAtMs }.thenBy { it.eventId }))
        }
    }
}

/** Conservative producer evidence for a single newly opened Exo playback.
 * Position samples are actual media positions, not preview or save-progress values.
 * Missing evidence and unverified source rebuilds are not replay events.
 * A seek splits observation into independent intervals; skipped time never counts.
 */
internal class ReplayPlaybackEvidence(
    private val owner: ReplayHistoryOwner,
    private val contentId: String,
    private val movie: Boolean,
    private val season: Int?,
    private val episode: Int?,
    private var eventId: java.util.UUID = java.util.UUID.randomUUID()
) {
    private data class Sample(val position: Long, val elapsed: Long, val playing: Boolean)
    private var last: Sample? = null
    private var duration = 0L
    // Disjoint half-open intervals, merged as playback advances. Rewatching
    // the same interval during this opening cannot inflate unique coverage.
    private val intervals = java.util.TreeMap<Long, Long>()
    private var covered = 0L
    private var lastElapsed = -1L
    private var rejected = false
    private var completed: ReplayHistoryEvent? = null
    internal data class Continuation(
        val owner: ReplayHistoryOwner, val contentId: String, val movie: Boolean,
        val season: Int?, val episode: Int?, val eventId: java.util.UUID,
        val mediaIdentity: String, val duration: Long, val position: Long,
        val intervals: List<Pair<Long, Long>>
    )
    fun checkpoint(mediaIdentity: String): Continuation? {
        val prior = last ?: return null
        if (rejected || completed != null || covered <= 0L || duration <= 0L ||
            prior.position <= 2000L || mediaIdentity.isBlank()) return null
        return Continuation(owner, contentId, movie, season, episode, eventId,
            mediaIdentity, duration, prior.position, intervals.map { it.key to it.value })
    }
    // No inferred progress or elapsed time between openings is credited.
    fun resumeFrom(saved: Continuation, mediaIdentity: String, position: Long,
        durationMs: Long, maxPositionGapMs: Long = 2500L): Boolean {
        if (rejected || completed != null || duration != 0L || last != null ||
            mediaIdentity.isBlank() || saved.mediaIdentity != mediaIdentity ||
            saved.owner != owner || saved.contentId != contentId || saved.movie != movie ||
            saved.season != season || saved.episode != episode || saved.duration != durationMs ||
            durationMs <= 0L || position <= 2000L || position > durationMs ||
            saved.position !in 2001L..durationMs ||
            maxPositionGapMs !in 2500L..15000L ||
            kotlin.math.abs(position - saved.position) > maxPositionGapMs ||
            saved.intervals.isEmpty() ||
            saved.intervals.any { (a,b) -> a < 0L || b <= a || b > durationMs }) return false
        eventId = saved.eventId
        duration = durationMs
        saved.intervals.forEach { (a,b) -> cover(a,b) }
        return true
    }
    fun invalidate() { rejected = true }
    fun discontinuity() { last = null }
    fun unexpectedDiscontinuity() { if (duration != 0L) invalidate() }

    private fun cover(from: Long, to: Long) {
        if (to <= from) return
        var start = from
        var end = to
        intervals.floorEntry(start)?.takeIf { it.value >= start }?.let {
            start = it.key
            end = maxOf(end, it.value)
            covered -= it.value - it.key
            intervals.remove(it.key)
        }
        while (true) {
            val next = intervals.ceilingEntry(start) ?: break
            if (next.key > end) break
            end = maxOf(end, next.value)
            covered -= next.value - next.key
            intervals.remove(next.key)
        }
        intervals[start] = end
        covered += end - start
    }
    fun sample(position: Long, durationMs: Long, elapsedMs: Long, playing: Boolean, speed: Float) {
        if (rejected || completed != null) return
        if (durationMs <= 0 || position < 0 || position > durationMs || elapsedMs < 0 ||
            elapsedMs < lastElapsed || (duration != 0L && durationMs != duration) ||
            !speed.isFinite() || speed <= 0f) { invalidate(); return }
        lastElapsed = elapsedMs
        val prior = last
        if (prior == null) {
            if (!playing) return
            if (duration == 0L) {
                if (position > 2000L) { invalidate(); return }
                duration = durationMs
            }
            // No interval between the old and new position after a seek.
        } else {
            val dt = elapsedMs - prior.elapsed
            val dp = position - prior.position
            if (dt < 0 || dp < 0 ||
                (dp > 0 && (dt <= 0L || dt > 2500L || dp.toDouble() > dt * speed.toDouble() + 350.0))) {
                invalidate(); return
            }
            if (prior.playing && playing) cover(prior.position, position)
        }
        last = Sample(position, elapsedMs, playing)
    }
    // MPV can drop its position property at EOF. A matching explicit EOF event
    // may use only the last observed near-end position, never an inferred duration.
    fun finishObservedEof(elapsedMs: Long, completedAtMs: Long): ReplayHistoryEvent? {
        val prior = last ?: return null
        if (elapsedMs < prior.elapsed || elapsedMs - prior.elapsed > 2500L) return null
        return finish(prior.position, duration, completedAtMs)
    }
    fun finish(position: Long, durationMs: Long, completedAtMs: Long): ReplayHistoryEvent? {
        if (rejected) return null
        completed?.let { return it }
        val prior = last ?: return null
        if (durationMs != duration || duration <= 0 || position !in 0..duration ||
            duration - position > 2000L || duration - prior.position > 2500L ||
            covered.toDouble() < duration * 0.9) return null
        val event = ReplayHistoryEvent(eventId, owner, contentId, movie, season, episode, completedAtMs)
        if (!event.valid()) return null
        completed = event
        return event
    }
}

/** Disk checkpoints are observed intervals, not completed events. */
internal fun ReplayPlaybackEvidence.Continuation.validForDisk(expected: ReplayHistoryOwner): Boolean =
    owner == expected && ReplayHistoryEvent(eventId, owner, contentId, movie, season, episode, 1L).valid() &&
        mediaIdentity.matches(Regex("[0-9a-f]{40}:[0-9]+:[1-9][0-9]*")) &&
        duration > 2000L && position in 2001L..duration && intervals.isNotEmpty() &&
        intervals.all { (a,b) -> a >= 0L && b > a && b <= duration } &&
        intervals.zipWithNext().all { (a,b) -> a.second < b.first }

/** A view of observed sessions only; legacy watched rows supply display names,
 * never additional events. Missing names do not expose raw provider identifiers.
 */
internal class ReplayHistoryPresentation(
    private val index: ReplayHistoryIndex,
    titles: ProfileHistoryIndex,
    ratings: Collection<com.nuvio.tv.domain.model.ScoutRatingEntry>? = null
) {
    data class Row(val eventId: java.util.UUID, val name: String?, val movie: Boolean,
        val season: Int?, val episode: Int?, val completedAtMs: Long,
        val sessions: Int, val rating: com.nuvio.tv.domain.model.ScoutRating?, val imported: Boolean)
    private val typedRatings = ratings.orEmpty().mapNotNull { entry ->
        val movie = when (entry.title.type.trim().lowercase()) {
            "movie" -> true
            "series", "tv" -> false
            else -> return@mapNotNull null
        }
        if (entry.title.id.isBlank() || entry.ratedAt <= 0) return@mapNotNull null
        (entry.title.id to movie) to entry
    }.groupBy({ it.first }, { it.second }).mapValues { (_, entries) ->
        // Ambiguous entries do not create a rating. Never infer taste from
        // viewing count, partial playback, or absence of an explicit rating.
        entries.distinct().singleOrNull()
    }
    val ratingsAvailable = ratings != null
    val summary get() = index.summary
    private val names = buildMap<Pair<String, Boolean>, String> {
        for (offset in 0 until titles.total step 100)
            titles.page(offset, 100).forEach { put(it.id to it.movie, it.name) }
    }
    val total: Int get() = index.total
    fun page(offset: Int, limit: Int): List<Row> = index.page(offset, limit).map {
        val rating = typedRatings[it.contentId to it.movie]
        Row(it.eventId, names[it.contentId to it.movie]?.takeIf(String::isNotBlank),
            it.movie, it.season, it.episode, it.completedAtMs, index.sessionsFor(it),
            rating?.rating, rating?.imported == true)
    }
}

internal fun replayHistoryDisplayOwner(profile: ProfileHistoryOwner, account: String?, live: Boolean): ReplayHistoryOwner? {
    if (!live || account.isNullOrBlank() || profile.stableId.isNullOrBlank()) return null
    return ReplayHistoryOwner(account, profile.stableId)
}

/** MPV native event identity; a missing entry ID is never a completion match. */
internal data class ReplayMpvIdentity(val relay: Long, val generation: Long, val entry: Long) {
    fun matches(currentRelay: Long, currentGeneration: Long, currentEntry: Long?): Boolean =
        relay == currentRelay && generation == currentGeneration && currentEntry == entry
    fun exactEof(reason: String, endedEntry: Long?, error: String?): Boolean =
        reason == "eof" && endedEntry == entry && error == null
}

/** Date grouping uses stored epoch milliseconds, never an estimate of watch time. */
internal data class HistoryPeriod(
    val year: Int?, val titles: List<ProfileHistoryIndex.Title>,
    val first: Long?, val last: Long?, val months: List<Int>,
    val ratings: Int?, val favorites: List<String>,
    val days: Map<java.time.LocalDate, List<ProfileHistoryIndex.Title>> = emptyMap(),
    val undatedTitles: List<ProfileHistoryIndex.Title> = emptyList(),
    val ratingRows: List<com.nuvio.tv.domain.model.ScoutRatingEntry> = emptyList(),
    val episodeRows: List<HistoryEpisode> = emptyList()
) {
    val films = titles.filter { it.movie }
    val shows = titles.filterNot { it.movie }
    val episodes = shows.sumOf { it.episodeCount }
}

internal data class HistoryEpisode(val series: ProfileHistoryIndex.Title, val season: Int, val episode: Int)

internal fun historyPeriods(
    items: List<WatchedItem>, ratings: Collection<com.nuvio.tv.domain.model.ScoutRatingEntry>?,
    now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
): List<HistoryPeriod> {
    fun date(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(zone)
    val valid = items.filter { it.contentId.isNotBlank() && it.contentType.trim().lowercase() in setOf("movie", "tv", "series") &&
        it.watchedAt in 100_000_000_000L..now }
    val local = ratings?.filter { !it.imported && it.ratedAt in 100_000_000_000L..now }
    // Only same-profile evidence, exact typed ID, no guessed artwork.
    fun typedKey(id: String, type: String): Pair<Boolean, String>? {
        if (id.isBlank()) return null
        return when (type.trim().lowercase()) {
            "movie" -> true to id
            "tv", "series" -> false to id
            else -> null
        }
    }
    val watchedPosters = items.mapNotNull { item ->
        val key = typedKey(item.contentId, item.contentType) ?: return@mapNotNull null
        item.poster?.takeIf(String::isNotBlank)?.let { key to it }
    }
    val ratingPosters = local.orEmpty().mapNotNull { vote ->
        val key = typedKey(vote.title.id, vote.title.type) ?: return@mapNotNull null
        vote.title.poster?.takeIf(String::isNotBlank)?.let { key to it }
    }
    val posterEvidence = (watchedPosters + ratingPosters)
        .groupBy({ it.first }, { it.second }).mapValues { (_, urls) -> urls.distinct().singleOrNull() }
    fun withPoster(title: ProfileHistoryIndex.Title): ProfileHistoryIndex.Title =
        if (!title.poster.isNullOrBlank()) title
        else title.copy(poster = posterEvidence[title.movie to title.id])

    val byYear = valid.groupBy { date(it.watchedAt).year }
    val votesByYear = local?.groupBy { date(it.ratedAt).year }
    fun period(year: Int?, rows: List<WatchedItem>): HistoryPeriod {
        val titles = ProfileHistoryIndex(rows).titles().map(::withPoster)
        val months = MutableList(12) { 0 }
        titles.forEach { months[date(it.lastWatched).monthValue - 1]++ }
        val votes = if (year == null) local else votesByYear?.getOrDefault(year, emptyList())
        val favorites = votes.orEmpty().filter { it.rating == com.nuvio.tv.domain.model.ScoutRating.LOVE }
            .sortedByDescending { it.ratedAt }.take(3).map { it.title.name }
        val series = titles.filterNot { it.movie }.associateBy { it.id }
        val episodeRows = rows.sortedByDescending { it.watchedAt }.mapNotNull { row ->
            if (row.contentType.trim().lowercase() !in setOf("series", "tv")) return@mapNotNull null
            val parent = series[row.contentId] ?: return@mapNotNull null
            HistoryEpisode(parent, row.season ?: return@mapNotNull null, row.episode ?: return@mapNotNull null)
        }.distinctBy { Triple(it.series.id, it.season, it.episode) }
        return HistoryPeriod(year, titles, rows.minOfOrNull { it.watchedAt }, rows.maxOfOrNull { it.watchedAt },
            months, votes?.size, favorites, rows.groupBy { date(it.watchedAt).toLocalDate() }
                .mapValues { (_, dayRows) -> ProfileHistoryIndex(dayRows).titles().map(::withPoster) },
            ratingRows = votes.orEmpty().sortedByDescending { it.ratedAt }, episodeRows = episodeRows)
    }
    val all = period(null, valid)
    val known = all.titles.map { it.movie to it.id }.toSet()
    val undated = items.filter { it.contentId.isNotBlank() && it.contentType.trim().lowercase() in setOf("movie", "tv", "series") &&
        it.watchedAt !in 100_000_000_000L..now }
        .groupBy { (it.contentType.trim().lowercase() == "movie") to it.contentId }
        .filterKeys { it !in known }.map { (key, rows) ->
            ProfileHistoryIndex.Title(key.second, key.first, rows.first().title, 0L,
                if (key.first) 0 else rows.filter { it.season != null && it.episode != null }.map { it.season to it.episode }.distinct().size,
                rows.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) })
        }.map(::withPoster).sortedBy { it.name }
    return listOf(all.copy(undatedTitles = undated)) + (byYear.keys + votesByYear?.keys.orEmpty()).sortedDescending()
        .map { year -> period(year, byYear[year].orEmpty()) }
}
