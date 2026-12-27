package com.nuvio.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.C
import com.nuvio.tv.core.scout.ask.DanPlusAiEntryPoint
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object PlayerAiSubtitleTranslator {
    const val DEFAULT_BATCH_SIZE = 45

    /**
     * Orders cue batches starting from the batch containing [currentPositionMs] forward to the end,
     * then fills in earlier batches in reverse so playback ahead gets PT-BR first.
     */
    fun buildPriorityBatchRanges(
        cues: List<SubtitleSyncCue>,
        currentPositionMs: Long,
        batchSize: Int = DEFAULT_BATCH_SIZE
    ): List<IntRange> {
        if (cues.isEmpty()) return emptyList()
        val anchorIndex = cues.indexOfFirst { it.endTimeMs >= currentPositionMs }.let { if (it >= 0) it else 0 }
        return buildBatchOrder(cues.size, anchorIndex, batchSize)
    }

    fun buildBatchOrder(
        totalCues: Int,
        anchorIndex: Int,
        batchSize: Int = DEFAULT_BATCH_SIZE
    ): List<IntRange> {
        if (totalCues <= 0) return emptyList()
        val size = batchSize.coerceAtLeast(1)
        val safeAnchor = anchorIndex.coerceIn(0, totalCues - 1)
        val batchCount = (totalCues + size - 1) / size
        val anchorBatch = safeAnchor / size
        val ranges = ArrayList<IntRange>(batchCount)

        fun rangeFor(batch: Int): IntRange {
            val start = batch * size
            val end = ((batch + 1) * size - 1).coerceAtMost(totalCues - 1)
            return start..end
        }

        for (b in anchorBatch until batchCount) ranges.add(rangeFor(b))
        for (b in (anchorBatch - 1) downTo 0) ranges.add(rangeFor(b))
        return ranges
    }

    fun buildSrtFromCues(cues: List<SubtitleSyncCue>, translatedTexts: List<String>): String {
        val sb = StringBuilder(cues.size * 48)
        for (i in cues.indices) {
            val cue = cues[i]
            val body = translatedTexts.getOrNull(i)?.ifBlank { cue.text } ?: cue.text
            sb.append(i + 1).append('\n')
            sb.append(formatSrtTime(cue.startTimeMs))
                .append(" --> ")
                .append(formatSrtTime(cue.endTimeMs.coerceAtLeast(cue.startTimeMs + 1L)))
                .append('\n')
            sb.append(body.trim()).append("\n\n")
        }
        return sb.toString()
    }

    fun formatSrtTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val minutes = (clamped % 3_600_000L) / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun cacheKeyFor(
        subtitleUrl: String,
        targetLanguage: String,
        contentFingerprint: String = ""
    ): String {
        val payload = if (contentFingerprint.isEmpty()) {
            "$targetLanguage|$subtitleUrl"
        } else {
            "$targetLanguage|$subtitleUrl|$contentFingerprint"
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
    }

    fun cacheFileFor(cacheDir: File, subtitleUrl: String, targetLanguage: String): File {
        val dir = File(cacheDir, "subtitles").also { it.mkdirs() }
        val digest = cacheKeyFor(subtitleUrl, targetLanguage)
        return File(dir, "ai_ptbr_$digest.srt")
    }
}

internal fun PlayerRuntimeController.cancelAiSubtitleTranslation(clearStatus: Boolean = true) {
    aiSubtitleTranslationJob?.cancel()
    aiSubtitleTranslationJob = null
    if (clearStatus) {
        _uiState.update {
            if (it.aiSubtitleTranslating || it.aiSubtitleStatus != null) {
                it.copy(aiSubtitleTranslating = false, aiSubtitleStatus = null)
            } else {
                it
            }
        }
    }
}

internal fun PlayerRuntimeController.translateSelectedAddonSubtitleAi(
    targetLanguage: String = "português brasileiro"
) {
    if (aiSubtitleTranslationJob?.isActive == true) return
    val state = _uiState.value
    val subtitle = state.selectedAddonSubtitle
    if (subtitle == null) {
        val internalTrack = state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)
        val codec = internalTrack?.codec.orEmpty().lowercase(Locale.US)
        val isBitmap = codec.contains("pgs") || codec.contains("vobsub") ||
            codec.contains("dvb") || codec.contains("hdmv") || codec.contains("dvd")
        val msg = when {
            internalTrack != null && isBitmap ->
                "Legenda em imagem (PGS/VobSub) não pode ser traduzida por IA. Escolha uma legenda de addon (SRT/VTT)."
            internalTrack != null ->
                "Selecione uma legenda de addon (SRT/VTT) para traduzir por IA."
            else ->
                "Nenhuma legenda ativa. Escolha uma legenda de addon (SRT/VTT) primeiro."
        }
        _uiState.update { it.copy(aiSubtitleTranslating = false, aiSubtitleStatus = msg) }
        return
    }

    val askService = runCatching {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            DanPlusAiEntryPoint::class.java
        ).askService()
    }.getOrNull()
    if (askService == null) {
        _uiState.update { it.copy(aiSubtitleTranslating = false, aiSubtitleStatus = "Central IA indisponível.") }
        return
    }

    cancelAiSubtitleTranslation(clearStatus = false)
    val subtitleUrl = subtitle.url

    aiSubtitleTranslationJob = scope.launch {
        try {
            _uiState.update {
                it.copy(
                    aiSubtitleTranslating = true,
                    aiSubtitleStatus = "Preparando legenda para tradução por IA…"
                )
            }

            val cacheFile = withContext(Dispatchers.IO) {
                PlayerAiSubtitleTranslator.cacheFileFor(context.cacheDir, subtitleUrl, targetLanguage)
            }
            if (withContext(Dispatchers.IO) { cacheFile.isFile && cacheFile.length() > 16L }) {
                val cachedSrt = withContext(Dispatchers.IO) { cacheFile.readText(Charsets.UTF_8) }
                if (!isActive || _uiState.value.selectedAddonSubtitle?.url != subtitleUrl) return@launch
                applyAiTranslatedSrtHot(subtitle, cachedSrt, cacheFile)
                _uiState.update {
                    it.copy(
                        aiSubtitleTranslating = false,
                        aiSubtitleStatus = "Legenda traduzida (PT-BR) aplicada do cache."
                    )
                }
                return@launch
            }

            val rawBody = withContext(Dispatchers.IO) {
                downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
            }
            if (!isActive || _uiState.value.selectedAddonSubtitle?.url != subtitleUrl) return@launch

            val sanitized = SubtitleMojibakeSanitizer.sanitize(rawBody).toString()
            val cues = withContext(Dispatchers.Default) {
                PlayerSubtitleCueParser.parseFromText(sanitized, subtitle.url)
            }
            if (cues.isEmpty()) {
                _uiState.update {
                    it.copy(
                        aiSubtitleTranslating = false,
                        aiSubtitleStatus = "Formato não suportado na tradução por IA. Escolha uma legenda SRT ou VTT."
                    )
                }
                return@launch
            }

            val currentPosMs = (currentPlaybackPositionMs() ?: _playbackTimeline.value.playbackPosition).coerceAtLeast(0L)
            val anchorIndex = cues.indexOfFirst { it.endTimeMs >= currentPosMs }.let { if (it >= 0) it else 0 }
            val batches = PlayerAiSubtitleTranslator.buildBatchOrder(cues.size, anchorIndex)
            val translatedTexts = ArrayList<String>(cues.size).apply {
                cues.forEach { add(it.text) }
            }
            val partialFile = File(cacheFile.parentFile, "${cacheFile.nameWithoutExtension}.partial.srt")
            var appliedBatches = 0

            for ((batchIdx, range) in batches.withIndex()) {
                if (!isActive || _uiState.value.selectedAddonSubtitle?.url != subtitleUrl) return@launch
                _uiState.update {
                    it.copy(
                        aiSubtitleTranslating = true,
                        aiSubtitleStatus = "Traduzindo legenda por IA (lote ${batchIdx + 1}/${batches.size})…"
                    )
                }

                val slice = range.map { cues[it].text }
                val (translatedSlice, failure) = askService.translateSubtitleLinesOutcome(
                    lines = slice,
                    targetLanguage = targetLanguage
                )
                if (!isActive || _uiState.value.selectedAddonSubtitle?.url != subtitleUrl) return@launch

                if (translatedSlice == null) {
                    val reason = askService.describeFailurePtBr(failure, "traduzir legendas")
                    val status = if (appliedBatches > 0) {
                        "Tradução parcial aplicada ($appliedBatches/${batches.size} lotes). $reason"
                    } else {
                        reason
                    }
                    _uiState.update { it.copy(aiSubtitleTranslating = false, aiSubtitleStatus = status) }
                    return@launch
                }

                var offset = 0
                for (cueIdx in range) {
                    val line = translatedSlice.getOrNull(offset)
                    if (!line.isNullOrBlank()) translatedTexts[cueIdx] = line
                    offset++
                }
                appliedBatches++

                val isFirst = batchIdx == 0
                val isLast = batchIdx == batches.lastIndex
                val shouldApplyNow = isFirst || isLast || (!isUsingMpvEngine()) || (batchIdx % 4 == 0)
                if (shouldApplyNow) {
                    val srt = withContext(Dispatchers.Default) {
                        PlayerAiSubtitleTranslator.buildSrtFromCues(cues, translatedTexts)
                    }
                    val targetFile = if (isLast) cacheFile else partialFile
                    withContext(Dispatchers.IO) {
                        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp")
                        tmp.writeText(srt, Charsets.UTF_8)
                        if (targetFile.exists()) targetFile.delete()
                        if (!tmp.renameTo(targetFile)) {
                            targetFile.writeText(srt, Charsets.UTF_8)
                            tmp.delete()
                        }
                        if (isLast && partialFile.exists()) partialFile.delete()
                    }
                    if (!isActive || _uiState.value.selectedAddonSubtitle?.url != subtitleUrl) return@launch
                    applyAiTranslatedSrtHot(subtitle, srt, targetFile)
                }
            }

            _uiState.update {
                it.copy(
                    aiSubtitleTranslating = false,
                    aiSubtitleStatus = "Legenda traduzida (PT-BR) aplicada (${cues.size} falas)."
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(PlayerRuntimeController.TAG, "AI subtitle translation failed: ${e.message}", e)
            _uiState.update {
                it.copy(
                    aiSubtitleTranslating = false,
                    aiSubtitleStatus = "Falha ao traduzir legenda por IA. Tente novamente."
                )
            }
        }
    }
}

private suspend fun PlayerRuntimeController.applyAiTranslatedSrtHot(
    subtitle: com.nuvio.tv.domain.model.Subtitle,
    srtContent: String,
    srtFile: File
) {
    if (isUsingMpvEngine()) {
        val wasPlaying = isPlaybackCurrentlyPlaying()
        val trackTitle = "${buildAddonSubtitleTrackId(subtitle)} [IA PT-BR]"
        val added = mpvView?.addAndSelectExternalSubtitle(
            url = srtFile.absolutePath,
            title = trackTitle,
            language = "por"
        ) == true
        if (added) {
            updateMpvAvailableTracks()
            keepMpvPlayingIfNeeded(wasPlaying)
        }
        return
    }

    if (isSidecarAddonSubtitleActive() && activeSidecarSubtitleKey == subtitle.url) {
        val parseResult = withContext(Dispatchers.Default) {
            parseSidecarTimedCuesRobust(srtContent, "ai_translated.srt")
        }
        if (parseResult.cues.isNotEmpty() && activeSidecarSubtitleKey == subtitle.url) {
            sidecarTimedCues = parseResult.cues
            lastSidecarCueSignature = null
            renderSidecarCuesAtCurrentPosition()
            return
        }
    }

    _exoPlayer?.let { player ->
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }
    startSidecarAddonSubtitle(
        subtitle = subtitle,
        rawBodyLoader = { srtContent }
    )
}
