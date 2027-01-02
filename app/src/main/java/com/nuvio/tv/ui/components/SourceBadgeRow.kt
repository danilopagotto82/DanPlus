package com.nuvio.tv.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridStreamFilter
import com.nuvio.tv.core.stream.SourcePrefetchPhase
import com.nuvio.tv.core.stream.SourcePrefetchSignal
import com.nuvio.tv.core.stream.SourcePrefetchPriority
import com.nuvio.tv.data.local.StreamAutoPlayMode
import java.util.Locale
import com.nuvio.tv.core.stream.showsReadyTick
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.domain.model.DebridStreamAudioChannel
import com.nuvio.tv.domain.model.DebridStreamAudioTag
import com.nuvio.tv.domain.model.DebridStreamQuality
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamVisualTag

private val SignatureGold = Color(0xFFE0C183)

@Composable
fun SourceBadgeRow(
    signal: SourcePrefetchSignal?,
    modifier: Modifier = Modifier,
    badgeHeight: androidx.compose.ui.unit.Dp = 22.dp,
    suppressTrueHdOnlyAtmos: Boolean = false
) {
    if (signal == null) return
    val phaseLabel = when (signal.phase) {
        SourcePrefetchPhase.SEARCHING -> R.string.details_source_line_searching
        SourcePrefetchPhase.AWAITING_LANGUAGE -> R.string.details_source_signature_language
        SourcePrefetchPhase.RANKED -> R.string.details_source_signature_ranked
        SourcePrefetchPhase.READY -> R.string.details_source_line_ready
        SourcePrefetchPhase.EMPTY -> R.string.details_source_signature_empty
        SourcePrefetchPhase.UNAVAILABLE -> R.string.details_source_signature_unavailable
        SourcePrefetchPhase.TIMED_OUT -> R.string.details_source_signature_timeout
    }
    val showDetails = !signal.badgesHidden &&
        (signal.phase == SourcePrefetchPhase.RANKED || signal.phase == SourcePrefetchPhase.READY)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.padding(start = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Image(
                painterResource(R.drawable.danplus_brand_mark),
                contentDescription = null,
                modifier = Modifier.size(21.dp).padding(1.dp),
                contentScale = ContentScale.Fit
            )
            Text(stringResource(R.string.details_source_signature), color = SignatureGold, fontSize = 13.sp)
        }
        if (!signal.badgesHidden) {
            signal.priority?.let { priority ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.details_source_signature_choice), color = Color(0xFF8BCBFA), fontSize = 12.sp, maxLines = 1)
                    Text(priorityText(priority), modifier = Modifier.weight(1f, fill = false),
                        color = Color.White.copy(alpha = .88f), fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                signal.phase == SourcePrefetchPhase.SEARCHING -> SourceLineSpinner()
                signal.showsReadyTick -> Icon(Icons.Default.CheckCircle, contentDescription = null,
                    tint = NuvioTheme.colors.Success, modifier = Modifier.size(14.dp))
            }
            Text(
                text = if (showDetails) stringResource(R.string.details_source_signature_selected) else stringResource(phaseLabel),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                fontSize = 12.sp,
                color = if (showDetails) Color(0xFF83DFA2) else Color.White.copy(alpha = .85f),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (showDetails && (signal.facts != null || signal.badges.isNotEmpty() || signal.fileSizeBytes != null)) {
                SourceBadges(
                    signal.facts,
                    signal.badges,
                    minOf(badgeHeight, 19.dp),
                    signal.fileSizeBytes,
                    signal.confirmedCache,
                    suppressTrueHdOnlyAtmos
                )
            }
        }
    }
}

@Composable
private fun priorityText(priority: SourcePrefetchPriority): String {
    val mode = stringResource(when (priority.mode) {
        StreamAutoPlayMode.MANUAL -> R.string.details_source_signature_manual
        StreamAutoPlayMode.FIRST_STREAM -> R.string.details_source_signature_first
        StreamAutoPlayMode.REGEX_MATCH -> R.string.details_source_signature_regex
        StreamAutoPlayMode.QUALITY_RANK -> R.string.details_source_signature_quality
    })
    val values = mutableListOf(mode)
    if (priority.prefersCache) values += stringResource(R.string.details_source_signature_cache)
    val preferences = priority.preferences.takeIf { priority.mode == StreamAutoPlayMode.QUALITY_RANK }
    val sourceAudio = preferences?.preferredLanguages?.firstOrNull()?.code
    val sourceSubtitles = preferences?.preferredSubtitleLanguages?.firstOrNull()
    if (preferences != null) {
        preferences.preferredResolutions.firstOrNull {
            it !in preferences.excludedResolutions && it != DebridStreamResolution.UNKNOWN &&
                (preferences.requiredResolutions.isEmpty() || it in preferences.requiredResolutions)
        }?.let { values += it.label }
        preferences.preferredQualities.firstOrNull {
            it !in preferences.excludedQualities && it != DebridStreamQuality.UNKNOWN &&
                (preferences.requiredQualities.isEmpty() || it in preferences.requiredQualities)
        }?.let { values += it.label }
    }
    (sourceAudio ?: priority.audioLanguage)?.let(::sourceLanguageLabel)?.let {
        values += stringResource(R.string.details_source_signature_audio, it)
    }
    (sourceSubtitles ?: priority.subtitleLanguage)?.let(::sourceLanguageLabel)?.let {
        values += stringResource(R.string.details_source_signature_subtitles, it)
    }
    return values.joinToString(" \u00b7 ")
}

private val sourceLanguageCode = Regex("[a-z]{2,3}(?:-[a-z]{2,4})?(?:-[a-z]{2})?")

internal fun sourceLanguageLabel(value: String): String? {
    val tag = value.lowercase(Locale.ROOT).replace('_', '-')
    if (tag in setOf("off", "none", "und", "auto") || !sourceLanguageCode.matches(tag)) return null
    return Locale.forLanguageTag(tag).toLanguageTag().takeUnless { it == "und" }?.uppercase(Locale.ROOT)
}

@Composable
private fun SourceBadges(
    facts: DirectDebridStreamFilter.StreamFacts?,
    fusionBadges: List<com.nuvio.tv.domain.model.StreamBadge>,
    badgeHeight: androidx.compose.ui.unit.Dp,
    fileSizeBytes: Long?,
    confirmedCache: Boolean,
    suppressTrueHdOnlyAtmos: Boolean = false
) {
    val atmosOnlyViaTrueHd = facts != null &&
        DebridStreamAudioTag.TRUEHD in facts.audioTags &&
        DebridStreamAudioTag.DD_PLUS !in facts.audioTags
    val importedLabels = fusionBadges.mapNotNull { sourceBadgeLabel(it.name, confirmedCache) }
        .filterNot { suppressTrueHdOnlyAtmos && atmosOnlyViaTrueHd && it.equals("Atmos", ignoreCase = true) }
    val useFusion = importedLabels.isNotEmpty()
    val resources = if (useFusion) emptyList() else facts?.let { sourceBadgeResources(it, suppressTrueHdOnlyAtmos) }.orEmpty()
    val group = facts?.releaseGroup?.let { sourceBadgeLabel(it) }.orEmpty()
    val hasChip = group.isNotBlank()
    val size = fileSizeBytes?.takeIf { it > 0 }
    val tailCount = (if (hasChip) 1 else 0) + (if (size != null) 1 else 0)
    Layout(
        content = {
            if (useFusion) {
                for (label in importedLabels) {
                    SourceMetadataChip(label)
                }
            } else {
                for (res in resources) {
                    Image(
                        painter = painterResource(id = res),
                        contentDescription = technicalBadgeLabel(res),
                        modifier = Modifier.height(badgeHeight),
                        contentScale = ContentScale.FillHeight
                    )
                }
            }
            if (hasChip) {
                SourceMetadataChip(group)
            }
            size?.let { StreamFileSizeBadge(it, sourceLine = true) }
        }
    ) { measurables, constraints ->
        // Greedy channels-first tail-drop (signed row rule): the spinner/tick and the
        // release-group chip always render; badges are kept in their priority order
        // (res, src, tech, audio, Atmos, channels) until the width budget is spent, so
        // overflow sheds the tail - channels first - instead of clipping. Unbounded
        // width keeps everything.
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val badges = placeables.dropLast(tailCount)
        val spacingPx = 9.dp.roundToPx()
        val budget = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val tail = placeables.takeLast(tailCount).let {
            if (it.sumOf { item -> item.width.toLong() } + spacingPx * (it.size - 1).coerceAtLeast(0) <= budget) {
                it
            } else {
                it.takeLast(1)
            }
        }
        val kept = mutableListOf<Placeable>()
        var used = tail.sumOf { it.width } + spacingPx * (tail.size - 1).coerceAtLeast(0)
        for (badge in badges) {
            val candidate = used + badge.width + if (used > 0) spacingPx else 0
            if (candidate > budget) break
            kept.add(badge)
            used = candidate
        }
        val rowWidth = used.coerceIn(constraints.minWidth, budget)
        val rowHeight = ((kept + tail).maxOfOrNull { it.height } ?: 0)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(rowWidth, rowHeight) {
            var x = 0
            for (p in kept) {
                p.placeRelative(x, (rowHeight - p.height) / 2)
                x += p.width + spacingPx
            }
            tail.forEach {
                it.placeRelative(x, (rowHeight - it.height) / 2)
                x += it.width + spacingPx
            }
        }
    }
}

private val safeSourceBadge = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} ._+()&\u00b7-]{0,31}")

private val cacheClaim = Regex("\\bcach(?:e|ed|eado|eada)\\b", RegexOption.IGNORE_CASE)

internal fun sourceBadgeLabel(value: String, confirmedCache: Boolean = false): String? =
    value.trim().takeIf {
        safeSourceBadge.matches(it) && !it.contains("www.", ignoreCase = true) &&
            (confirmedCache || !cacheClaim.containsMatchIn(it))
    }

@Composable
internal fun SourceMetadataChip(label: String) {
    Text(label, fontSize = 12.sp, color = Color.White.copy(alpha = .9f),
        modifier = Modifier.background(Color.White.copy(alpha = .08f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 2.dp))
}

internal fun sourceBadgeResources(
    facts: DirectDebridStreamFilter.StreamFacts,
    suppressTrueHdOnlyAtmos: Boolean = false
): List<Int> {
    val out = mutableListOf<Int>()
    when (facts.resolution) {
        DebridStreamResolution.P2160 -> out.add(R.drawable.badge_res_2160)
        DebridStreamResolution.P1080 -> out.add(R.drawable.badge_res_1080)
        DebridStreamResolution.P720 -> out.add(R.drawable.badge_res_720)
        DebridStreamResolution.P480 -> out.add(R.drawable.badge_res_480)
        else -> Unit
    }
    when (facts.quality) {
        DebridStreamQuality.BLURAY_REMUX -> out.add(R.drawable.badge_remux)
        DebridStreamQuality.BLURAY -> out.add(R.drawable.badge_bluray)
        DebridStreamQuality.WEB_DL -> out.add(R.drawable.badge_webdl)
        DebridStreamQuality.WEBRIP -> out.add(R.drawable.badge_webrip)
        DebridStreamQuality.HDTV -> out.add(R.drawable.badge_hdtv)
        DebridStreamQuality.DVDRIP -> out.add(R.drawable.badge_dvdrip)
        else -> Unit
    }
    val v = facts.visualTags
    when {
        DebridStreamVisualTag.DV in v || DebridStreamVisualTag.DV_ONLY in v || DebridStreamVisualTag.HDR_DV in v ->
            out.add(R.drawable.badge_dv)
        DebridStreamVisualTag.HDR10_PLUS in v -> out.add(R.drawable.badge_hdr10_plus)
        DebridStreamVisualTag.HDR10 in v -> out.add(R.drawable.badge_hdr10)
        DebridStreamVisualTag.HDR in v || DebridStreamVisualTag.HDR_ONLY in v -> out.add(R.drawable.badge_hdr)
        else -> Unit
    }
    val a = facts.audioTags
    when {
        DebridStreamAudioTag.TRUEHD in a -> out.add(R.drawable.badge_truehd)
        DebridStreamAudioTag.DTS_HD_MA in a -> out.add(R.drawable.badge_dts_hd_ma)
        DebridStreamAudioTag.DTS_X in a -> out.add(R.drawable.badge_dts_x)
        DebridStreamAudioTag.DTS_HD in a -> out.add(R.drawable.badge_dts_hd)
        DebridStreamAudioTag.DD_PLUS in a -> out.add(R.drawable.badge_ddp)
        DebridStreamAudioTag.DTS in a || DebridStreamAudioTag.DTS_ES in a -> out.add(R.drawable.badge_dts)
        DebridStreamAudioTag.DD in a -> out.add(R.drawable.badge_dd)
        else -> Unit
    }
    val atmosOnlyViaTrueHd = DebridStreamAudioTag.TRUEHD in a && DebridStreamAudioTag.DD_PLUS !in a
    if (DebridStreamAudioTag.ATMOS in a && !(suppressTrueHdOnlyAtmos && atmosOnlyViaTrueHd)) {
        out.add(R.drawable.badge_atmos)
    }
    val ch = facts.audioChannels
    when {
        DebridStreamAudioChannel.CH_7_1 in ch -> out.add(R.drawable.badge_ch_7_1)
        DebridStreamAudioChannel.CH_5_1 in ch -> out.add(R.drawable.badge_ch_5_1)
        else -> Unit
    }
    return out
}

private fun technicalBadgeLabel(res: Int): String? = when (res) {
    R.drawable.badge_res_2160 -> "2160p"
    R.drawable.badge_res_1080 -> "1080p"
    R.drawable.badge_res_720 -> "720p"
    R.drawable.badge_res_480 -> "480p"
    R.drawable.badge_remux -> "REMUX"
    R.drawable.badge_bluray -> "Blu-ray"
    R.drawable.badge_webdl -> "WEB-DL"
    R.drawable.badge_webrip -> "WEBRip"
    R.drawable.badge_hdtv -> "HDTV"
    R.drawable.badge_dvdrip -> "DVDRip"
    R.drawable.badge_dv -> "Dolby Vision"
    R.drawable.badge_hdr10_plus -> "HDR10+"
    R.drawable.badge_hdr10 -> "HDR10"
    R.drawable.badge_hdr -> "HDR"
    R.drawable.badge_truehd -> "TrueHD"
    R.drawable.badge_dts_hd_ma -> "DTS-HD MA"
    R.drawable.badge_dts_x -> "DTS:X"
    R.drawable.badge_dts_hd -> "DTS-HD"
    R.drawable.badge_ddp -> "Dolby Digital Plus"
    R.drawable.badge_dts -> "DTS"
    R.drawable.badge_dd -> "Dolby Digital"
    R.drawable.badge_atmos -> "Dolby Atmos"
    R.drawable.badge_ch_7_1 -> "7.1"
    R.drawable.badge_ch_5_1 -> "5.1"
    else -> null
}

@Composable
private fun SourceLineSpinner() {
    val transition = rememberInfiniteTransition(label = "sourceLineSpinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing)),
        label = "sourceLineSpinnerAngle"
    )
    Canvas(modifier = Modifier.size(14.dp)) {
        drawArc(
            color = Color.White.copy(alpha = 0.15f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = 2.dp.toPx())
        )
        drawArc(
            color = SignatureGold,
            startAngle = angle,
            sweepAngle = 90f,
            useCenter = false,
            style = Stroke(width = 2.dp.toPx())
        )
    }
}