package com.nuvio.tv.core.debrid

import com.nuvio.tv.domain.model.Stream
import java.util.Locale

/**
 * Parses a file size out of free-text stream metadata. Addons like Torrentio
 * embed the size in the stream title (e.g. "👤 12 💾 1.81 GB ⚙️ TPB") instead
 * of providing a structured size field, so this is the last-resort fallback
 * for size display, filtering, and sorting.
 */
object StreamTextSizeParser {

    private val SIZE_REGEX = Regex(
        """(\d+(?:[.,]\d+)?)\s*([TGMK])i?B\b""",
        RegexOption.IGNORE_CASE
    )

    private const val KILO = 1024.0

    private val SEASON_PACK_REGEX = Regex(
        """(?i)(?:\bS\d{1,2}\b(?!\s*E\d{1,3})|\bSeason\s*\d{1,2}\b|\bComplete\b|\bS\d{1,2}\s*-\s*S?\d{1,2}\b)"""
    )
    private const val SEASON_PACK_SUSPECT_BYTES = 25L * 1024L * 1024L * 1024L

    /**
     * Canonical stream size resolution: structured fields first, free-text
     * parsing as last resort. Shared by formatting, filtering, and sorting so
     * the fallback chain cannot drift between call sites.
     *
     * For series episodes coming from a season pack (e.g. TorBox), prefers the
     * individual episode's [StreamBehaviorHints.videoSize] over a whole-season
     * pack size so network speed warnings are not triggered falsely.
     */
    fun effectiveSizeBytes(stream: Stream): Long? {
        val rawSize = stream.clientResolve?.stream?.raw?.size?.takeIf { it > 0L }
        val videoSize = stream.behaviorHints?.videoSize?.takeIf { it > 0L }
        val cachedSize = stream.debridCacheStatus?.cachedSize?.takeIf { it > 0L }
        val textSize = sizeBytesFromStreamText(stream)

        if (isEpisodeFromSeasonPack(stream)) {
            if (videoSize != null && (rawSize == null || videoSize < rawSize)) return videoSize
            if (rawSize != null && rawSize >= SEASON_PACK_SUSPECT_BYTES) {
                if (textSize != null && textSize < rawSize) return textSize
            }
            if (cachedSize != null && cachedSize >= SEASON_PACK_SUSPECT_BYTES) {
                if (videoSize != null) return videoSize
                if (textSize != null && textSize < cachedSize) return textSize
            }
        }

        return rawSize
            ?: videoSize
            ?: cachedSize
            ?: textSize
    }

    internal fun isEpisodeFromSeasonPack(stream: Stream): Boolean {
        val resolve = stream.clientResolve
        val isEpisode = (resolve?.episode != null || resolve?.season != null) ||
            (resolve?.mediaType.equals("series", ignoreCase = true))
        if (!isEpisode) return false
        val packHints = listOfNotNull(
            resolve?.torrentName,
            stream.title,
            stream.description,
            stream.name
        ).joinToString(" ")
        return SEASON_PACK_REGEX.containsMatchIn(packHints)
    }

    fun sizeBytesFromText(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val match = SIZE_REGEX.find(text) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val multiplier = when (match.groupValues[2].uppercase(Locale.ROOT)) {
            "T" -> KILO * KILO * KILO * KILO
            "G" -> KILO * KILO * KILO
            "M" -> KILO * KILO
            "K" -> KILO
            else -> return null
        }
        return (value * multiplier).toLong().takeIf { it > 0L }
    }

    fun sizeBytesFromStreamText(stream: Stream): Long? =
        sizeBytesFromText(stream.description)
            ?: sizeBytesFromText(stream.title)
            ?: sizeBytesFromText(stream.name)
}
