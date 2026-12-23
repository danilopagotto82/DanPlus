package com.nuvio.tv.core.player

import com.nuvio.tv.domain.model.DebridStreamLanguage
import android.os.SystemClock
import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.Stream

/**
 * Deterministic quality ranking for auto-select (TRaSH-aligned), using the
 * same fact extraction as the Direct Debrid list (DirectDebridStreamFilter) so
 * one preferences object drives the list and the auto-pick across all sources.
 *
 * Order: resolution -> quality -> preferred release group -> visual tags ->
 * audio tags -> channels -> preferred subtitle language -> encode -> size (desc) -> container.
 * Ties keep incoming order (stable sort).
 *
 * Exclusions are applied first. Required subtitle languages narrow the pool only
 * when at least one eligible source explicitly advertises a matching subtitle;
 * otherwise the original candidate pool remains available.
 */
object StreamQualityRank {

    private val CONTAINER_MKV = Regex("\\.mkv\\b|\\bmkv\\b", RegexOption.IGNORE_CASE)
    private val DEFAULT_PREFERENCES = DebridStreamPreferences()

    /** Stable, deterministic best-first ordering of the given streams. */
    fun rank(
        streams: List<Stream>,
        preferences: DebridStreamPreferences? = null,
        languageChoice: PlaybackLanguageChoice = PlaybackLanguageChoice.DEFAULT,
        contentName: String? = null
    ): List<Stream> {
        val eligible = StreamAutoPlaySelector.languageEligible(streams, languageChoice, preferences, contentName)
        if (eligible.size <= 1) return eligible
        val effective = if (languageChoice == PlaybackLanguageChoice.DEFAULT) {
            preferences ?: DEFAULT_PREFERENCES
        } else {
            languageChoice.sourcePreferences(preferences ?: DEFAULT_PREFERENCES)
        }
        // Times the three cost centres separately: fact extraction, the exclusion
        // filter, and the sort. Logging only.
        val rankT0 = SystemClock.elapsedRealtime()
        val facts = eligible.map {
            val facts = DirectDebridStreamFilter.factsFor(it, effective)
            if (languageChoice == PlaybackLanguageChoice.DUBBED && DebridStreamLanguage.PT !in facts.languages) {
                facts.copy(languages = facts.languages + DebridStreamLanguage.PT)
            } else facts
        }
        val rankFactsMs = SystemClock.elapsedRealtime() - rankT0
        val basePool = eligible.indices.filter {
            DirectDebridStreamFilter.passesExclusionFilters(facts[it], effective)
        }
        val requiredSubtitlePool = if (effective.requiredSubtitleLanguages.isEmpty()) {
            emptyList()
        } else {
            basePool.filter { DirectDebridStreamFilter.passesRequiredSubtitleFilters(facts[it], effective) }
        }
        val pool = requiredSubtitlePool.takeIf { it.isNotEmpty() }
            ?: basePool.ifEmpty { eligible.indices.toList() }
        val rankFilterMs = SystemClock.elapsedRealtime() - rankT0 - rankFactsMs
        val containers = IntArray(eligible.size)
        pool.forEach { containers[it] = containerScore(eligible[it]) }
        val audioRanks = if (languageChoice == PlaybackLanguageChoice.DUBBED) {
            eligible.map { DirectDebridStreamFilter.portugueseAudioRank(it, contentName) }
        } else null
        val ranked = pool.sortedWith(bestFirst({ facts[it] }, { audioRanks?.get(it) ?: 0 }, { containers[it] }))
            .map(eligible::get)
        val rankSortMs = SystemClock.elapsedRealtime() - rankT0 - rankFactsMs - rankFilterMs
        android.util.Log.i(
            "StreamQualityRank",
            "R1_SPLIT in=${streams.size} pool=${pool.size} " +
                "facts=${rankFactsMs}ms filter=${rankFilterMs}ms sort=${rankSortMs}ms " +
                "total=${SystemClock.elapsedRealtime() - rankT0}ms"
        )
        return ranked
    }

    /**
     * The same order for a whole list, as indices into [streams], with the streams the preferences exclude
     * reported apart instead of dropped.
     */
    fun order(
        streams: List<Stream>,
        preferences: DebridStreamPreferences? = null
    ): StreamOrder {
        val effective = preferences ?: DEFAULT_PREFERENCES
        val facts = streams.map { DirectDebridStreamFilter.factsFor(it, effective) }
        val containers = streams.map(::containerScore)
        val baseEligible = streams.indices.filter {
            DirectDebridStreamFilter.passesExclusionFilters(facts[it], effective)
        }
        val requiredSubtitleEligible = if (effective.requiredSubtitleLanguages.isEmpty()) {
            emptyList()
        } else {
            baseEligible.filter { DirectDebridStreamFilter.passesRequiredSubtitleFilters(facts[it], effective) }
        }
        val excluded = if (requiredSubtitleEligible.isNotEmpty()) {
            streams.indices.filterTo(HashSet()) { it !in requiredSubtitleEligible }
        } else {
            streams.indices.filterTo(HashSet()) {
                !DirectDebridStreamFilter.passesExclusionFilters(facts[it], effective)
            }
        }
        return StreamOrder(streams.indices.sortedWith(bestFirst({ facts[it] }, { 0 }, { containers[it] })), excluded)
    }

    data class StreamOrder(val bestFirst: List<Int>, val excluded: Set<Int>)

    private fun <T> bestFirst(
        facts: (T) -> DirectDebridStreamFilter.StreamFacts,
        audioLanguageRank: (T) -> Int,
        container: (T) -> Int
    ): Comparator<T> =
        compareBy<T> { facts(it).resolutionRank }
            .thenBy { facts(it).qualityRank }
            .thenBy { facts(it).groupRank }
            .thenBy { facts(it).visualRank }
            .thenBy { facts(it).audioRank }
            .thenBy { facts(it).channelRank }
            .thenBy(audioLanguageRank)
            .thenBy { facts(it).subtitleRank }
            .thenBy { facts(it).encodeRank }
            .thenByDescending { facts(it).size ?: -1L }
            .thenByDescending { container(it) }

    internal fun containerScore(stream: Stream): Int {
        val text = listOfNotNull(
            stream.behaviorHints?.filename,
            stream.getStreamUrl(),
            stream.name,
            stream.title,
            stream.description
        ).joinToString(" ")
        return if (CONTAINER_MKV.containsMatchIn(text)) 1 else 0
    }
}
