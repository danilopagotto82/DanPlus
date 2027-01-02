package com.nuvio.tv.core.ordemcerta

import kotlin.math.abs

/**
 * Editorial visual identity for each Ordem Certa universe card (Vitrine Editorial).
 * Pure data model with ARGB longs so unit tests run cleanly on JVM without Android runtime.
 */
internal data class OcEditorialPalette(
    val topArgb: Long,
    val midArgb: Long,
    val accentArgb: Long,
    val categoryCode: String,
    val categoryLabel: String
)

internal fun ocEditorialPaletteFor(universeId: String): OcEditorialPalette {
    val category = OcEditorialCategory.forId(universeId)
    if (category != null) return paletteForCategory(category)
    val fallback = FALLBACK_PALETTES[abs(universeId.hashCode()) % FALLBACK_PALETTES.size]
    return fallback
}

private fun paletteForCategory(category: OcEditorialCategory): OcEditorialPalette = when (category) {
    OcEditorialCategory.HEROES -> OcEditorialPalette(0xFF5C1920, 0xFF1F0C14, 0xFFE11D48, "HERO", "HERÓIS")
    OcEditorialCategory.ACTION -> OcEditorialPalette(0xFF562914, 0xFF1E100C, 0xFFF59E0B, "ACTION", "AÇÃO")
    OcEditorialCategory.SPY -> OcEditorialPalette(0xFF423616, 0xFF18140C, 0xFFD4AF37, "SPY", "ESPIONAGEM")
    OcEditorialCategory.SPACE -> OcEditorialPalette(0xFF133858, 0xFF0A1728, 0xFF38BDF8, "SPACE", "SCI-FI")
    OcEditorialCategory.HORROR -> OcEditorialPalette(0xFF44142B, 0xFF170B14, 0xFFFB7185, "HORROR", "TERROR")
    OcEditorialCategory.FANTASY -> OcEditorialPalette(0xFF133E37, 0xFF0A1B1A, 0xFF2DD4BF, "FANTASY", "FANTASIA")
    OcEditorialCategory.CRIME -> OcEditorialPalette(0xFF283148, 0xFF101522, 0xFF94A3B8, "CRIME", "CRIME")
    OcEditorialCategory.HISTORY -> OcEditorialPalette(0xFF4F2817, 0xFF1C100C, 0xFFD97706, "HISTORY", "ÉPICO")
    OcEditorialCategory.ANIME -> OcEditorialPalette(0xFF361B59, 0xFF140C24, 0xFFA855F7, "ANIME", "ANIME")
    OcEditorialCategory.FAMILY -> OcEditorialPalette(0xFF12414C, 0xFF0A1A22, 0xFF2DD4BF, "FAMILY", "FAMÍLIA")
    OcEditorialCategory.COMEDY -> OcEditorialPalette(0xFF4F3714, 0xFF1C150B, 0xFFFBBF24, "COMEDY", "COMÉDIA")
    OcEditorialCategory.LEGACY -> OcEditorialPalette(0xFF4A3A14, 0xFF19150B, 0xFFD4AF37, "LEGACY", "LEGADO")
    OcEditorialCategory.BRAZIL -> OcEditorialPalette(0xFF14422C, 0xFF0A1C16, 0xFF34D399, "BRAZIL", "BRASIL")
    OcEditorialCategory.ADVENTURE -> OcEditorialPalette(0xFF1B3F2E, 0xFF0B1B16, 0xFF4ADE80, "ADVENTURE", "AVENTURA")
    OcEditorialCategory.DRAMA -> OcEditorialPalette(0xFF252854, 0xFF0F1124, 0xFF818CF8, "DRAMA", "DRAMA")
    OcEditorialCategory.OTHER -> OcEditorialPalette(0xFF1B2746, 0xFF0C1222, 0xFFD4AF37, "OTHER", "SAGA")
}

private val FALLBACK_PALETTES = listOf(
    OcEditorialPalette(0xFF1B2746, 0xFF0C1222, 0xFFD4AF37, "SAGA", "UNIVERSO"),
    OcEditorialPalette(0xFF133E37, 0xFF0A1B1A, 0xFF2DD4BF, "SAGA", "UNIVERSO"),
    OcEditorialPalette(0xFF361B59, 0xFF140C24, 0xFFA855F7, "SAGA", "UNIVERSO"),
    OcEditorialPalette(0xFF4A3A14, 0xFF19150B, 0xFFD4AF37, "SAGA", "UNIVERSO")
)

/**
 * A chapter / arc inside an Ordem Certa journey.
 * Preserves exact editorial order without reordering titles or promoting unnavigable items.
 */
internal data class OcJourneyChapter(
    val index: Int,
    val id: String,
    val title: String,
    val yearRange: String?,
    val entries: List<OcCardModel>,
    val watchedCount: Int,
    val nextEntry: OcCardModel?
) {
    val chapterCode: String get() = "CAPÍTULO ${index.toString().padStart(2, '0')}"
    val totalCount: Int get() = entries.size
}

private fun extractYearInt(raw: String?): Int? =
    raw?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }

private fun computeYearRange(entries: List<OcCardModel>): String? {
    val years = entries.mapNotNull { extractYearInt(it.year) }
    if (years.isEmpty()) return null
    val min = years.min()
    val max = years.max()
    return if (min == max) min.toString() else "$min – $max"
}

private fun firstNavigableUnwatched(entries: List<OcCardModel>, watchedEntries: Set<String>): OcCardModel? =
    entries.firstOrNull {
        it.id !in watchedEntries && it.navigation != null && it.releaseStatus != "upcoming"
    }

/**
 * Groups journey entries into chapters/arcs:
 * 1. Explicit `division` (or `editorialSegment`) whenever present, preserving editorial order.
 * 2. Balanced era/act fallback for long journeys (>= 6 entries) without explicit divisions.
 * 3. Single chapter for compact journeys (< 6 entries) without explicit divisions.
 */
internal fun ocGroupJourneyChapters(
    cards: List<OcCardModel>,
    watchedEntries: Set<String> = emptySet()
): List<OcJourneyChapter> {
    if (cards.isEmpty()) return emptyList()

    val hasExplicitDivision = cards.any { !it.division.isNullOrBlank() || !it.editorialSegment.isNullOrBlank() }
    if (hasExplicitDivision) {
        data class Bucket(val label: String, val orderHint: Int?, val firstIndex: Int, val items: MutableList<OcCardModel>)
        val buckets = mutableListOf<Bucket>()
        for ((idx, card) in cards.withIndex()) {
            val rawLabel = card.division?.takeIf { it.isNotBlank() }
                ?: card.editorialSegment?.takeIf { it.isNotBlank() }
                ?: "Continuação"
            val last = buckets.lastOrNull()
            if (last != null && last.label.equals(rawLabel, ignoreCase = true)) {
                last.items.add(card)
            } else {
                buckets.add(Bucket(rawLabel, card.divisionOrder, idx, mutableListOf(card)))
            }
        }
        return buckets.mapIndexed { i, bucket ->
            val entries = bucket.items.toList()
            OcJourneyChapter(
                index = i + 1,
                id = "chapter_${i + 1}",
                title = bucket.label,
                yearRange = computeYearRange(entries),
                entries = entries,
                watchedCount = entries.count { it.id in watchedEntries },
                nextEntry = firstNavigableUnwatched(entries, watchedEntries)
            )
        }
    }

    if (cards.size < 6) {
        return listOf(
            OcJourneyChapter(
                index = 1,
                id = "chapter_1",
                title = "Jornada Completa",
                yearRange = computeYearRange(cards),
                entries = cards,
                watchedCount = cards.count { it.id in watchedEntries },
                nextEntry = firstNavigableUnwatched(cards, watchedEntries)
            )
        )
    }

    val targetChunk = when {
        cards.size <= 10 -> 4
        cards.size <= 18 -> 5
        else -> 6
    }
    val chunks = cards.chunked(targetChunk)
    return chunks.mapIndexed { i, entries ->
        val range = computeYearRange(entries)
        val actTitle = when {
            i == 0 -> "Origem da Saga"
            i == chunks.lastIndex -> "Ato Final"
            range != null -> "Era $range"
            else -> "Parte ${i + 1}"
        }
        OcJourneyChapter(
            index = i + 1,
            id = "chapter_${i + 1}",
            title = actTitle,
            yearRange = range,
            entries = entries,
            watchedCount = entries.count { it.id in watchedEntries },
            nextEntry = firstNavigableUnwatched(entries, watchedEntries)
        )
    }
}

/**
 * Raw cast item decoupled from Android/Retrofit so character deduplication is 100% unit-testable.
 */
internal data class OcRawCastCredit(
    val actorName: String,
    val characterName: String?,
    val photoUrl: String?,
    val tmdbPersonId: Int? = null
)

internal data class OcChapterCharacter(
    val identityKey: String,
    val displayName: String,
    val actorName: String,
    val photoUrl: String?,
    val debutEntryId: String,
    val debutTitle: String,
    val debutYear: String?,
    val met: Boolean
)

internal data class OcCharacterStats(
    val met: Int,
    val total: Int
)

private fun normalizeCharacterKey(credit: OcRawCastCredit): String {
    val personId = credit.tmdbPersonId?.takeIf { it > 0 }
    if (personId != null) return "person:$personId"
    val base = (credit.characterName?.takeIf { it.isNotBlank() } ?: credit.actorName)
        .lowercase()
        .replace(Regex("""\([^)]*\)"""), "")
        .replace(Regex("""[^a-z0-9]+"""), " ")
        .trim()
    return "name:${base.ifBlank { credit.actorName.lowercase().trim() }}"
}

private fun cleanCharacterDisplayName(credit: OcRawCastCredit): String {
    val raw = credit.characterName?.trim().orEmpty()
    if (raw.isBlank()) return credit.actorName.trim()
    val primary = raw.substringBefore('/').substringBefore(" (voice)").substringBefore(" (uncredited)").trim()
    return primary.ifBlank { credit.actorName.trim() }
}

/**
 * Builds the "APRESENTANDO" (Introducing) character list for a chapter:
 * - Walks entries in exact editorial order.
 * - Deduplicates against prior chapters and within the current chapter by first appearance.
 * - Marks `met = true` strictly when the debut entry is in `watchedEntries`.
 */
internal fun ocBuildIntroducingCharacters(
    chapterEntries: List<OcCardModel>,
    creditsByEntryId: Map<String, List<OcRawCastCredit>>,
    watchedEntries: Set<String>,
    alreadyIntroducedKeys: Set<String> = emptySet(),
    maxPerChapter: Int = 9,
    maxPerEntry: Int = 4
): Pair<List<OcChapterCharacter>, OcCharacterStats> {
    val seen = alreadyIntroducedKeys.toMutableSet()
    val introduced = mutableListOf<OcChapterCharacter>()

    for (entry in chapterEntries) {
        val cast = creditsByEntryId[entry.id].orEmpty()
        var addedFromEntry = 0
        for (credit in cast) {
            if (addedFromEntry >= maxPerEntry) break
            if (credit.actorName.isBlank() && credit.characterName.isNullOrBlank()) continue
            val key = normalizeCharacterKey(credit)
            if (!seen.add(key)) continue
            introduced.add(
                OcChapterCharacter(
                    identityKey = key,
                    displayName = cleanCharacterDisplayName(credit),
                    actorName = credit.actorName.trim(),
                    photoUrl = credit.photoUrl,
                    debutEntryId = entry.id,
                    debutTitle = entry.title,
                    debutYear = entry.year,
                    met = entry.id in watchedEntries
                )
            )
            addedFromEntry++
        }
    }

    val total = introduced.size
    val met = introduced.count { it.met }
    return introduced.take(maxPerChapter) to OcCharacterStats(met = met, total = total)
}
