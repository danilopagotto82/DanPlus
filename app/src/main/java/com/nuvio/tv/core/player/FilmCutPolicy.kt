package com.nuvio.tv.core.player

import java.util.Locale
import java.text.Normalizer

/** Evidence for the cut, never inferred from runtime, resolution or remaster alone. */
internal enum class FilmCut { THEATRICAL, EXTENDED, DIRECTORS, FINAL_CUT, UNRATED, UNCUT }
internal data class FilmCutEvidence(val cuts: Set<FilmCut>, val remastered: Boolean, val ambiguous: Boolean) {
    fun matches(selected: FilmCut): Boolean = !ambiguous && cuts == setOf(selected)
}

/** Separate from thumbnail matching, whose loose labels are not sufficient for playback eligibility. */
internal object FilmCutPolicy {
    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace("'", "").replace("’", "")
            .replace(Regex("[^a-z0-9]+"), " ").trim()

    private val patterns = mapOf(
        FilmCut.THEATRICAL to Regex("\\b(theatrical(?: cut| version)?|versao de cinema|corte de cinema)\\b"),
        FilmCut.EXTENDED to Regex("\\b(extended(?: cut| edition| version)?|versao estendida|edicao estendida)\\b"),
        FilmCut.DIRECTORS to Regex("\\b(directors? cut|corte do diretor|versao do diretor)\\b"),
        FilmCut.FINAL_CUT to Regex("\\bfinal cut\\b"),
        FilmCut.UNRATED to Regex("\\bunrated\\b"),
        FilmCut.UNCUT to Regex("\\b(uncut|sem cortes)\\b")
    )
    private val remaster = Regex("\\b(remastered|remasterizado|remasterizada)\\b")
    private val negation = Regex("\\b(not|non|no|without|nao)\\b")

    fun evidence(edition: String?, extended: Boolean?, theatrical: Boolean?, remastered: Boolean?, unrated: Boolean?,
                 filename: String?, knownTitle: String?): FilmCutEvidence {
        val explicit = normalize(edition.orEmpty())
        // Only inspect the suffix of a filename when its title prefix is known.
        // No descriptions, URLs, addon names, duration or guessing from missing tags.
        val title = normalize(knownTitle.orEmpty())
        val file = normalize(filename.orEmpty().substringAfterLast('/').substringAfterLast('\\'))
        val suffix = if (title.isNotEmpty() && file.startsWith("$title ")) file.removePrefix("$title ") else ""
        val tagged = patterns.filterValues { it.containsMatchIn(explicit) }.keys
        val named = patterns.filterValues { it.containsMatchIn(suffix) }.keys
        val flags = buildSet {
            if (extended == true) add(FilmCut.EXTENDED)
            if (theatrical == true) add(FilmCut.THEATRICAL)
            if (unrated == true) add(FilmCut.UNRATED)
        }
        val cuts = tagged + named + flags
        val contradictory = (extended == false && FilmCut.EXTENDED in cuts) ||
            (theatrical == false && FilmCut.THEATRICAL in cuts) ||
            (unrated == false && FilmCut.UNRATED in cuts)
        val ambiguous = cuts.size > 1 || contradictory ||
            (tagged.isNotEmpty() && negation.containsMatchIn(explicit)) ||
            (named.isNotEmpty() && negation.containsMatchIn(suffix))
        return FilmCutEvidence(cuts, remastered == true || remaster.containsMatchIn(explicit) ||
            remaster.containsMatchIn(suffix), ambiguous)
    }

    /** Filter before ranking. A miss is empty, never an implicit change of cut. */
    fun <T> eligible(candidates: List<T>, selected: FilmCut?, evidence: (T) -> FilmCutEvidence): List<T> =
        if (selected == null) candidates else candidates.filter { evidence(it).matches(selected) }

    /** Stable cache-first ordering of an already eligible pool; not a playability decision. */
    fun <T> preferConfirmedCache(candidates: List<T>, confirmed: (T) -> Boolean): List<T> =
        candidates.sortedByDescending(confirmed)
}
