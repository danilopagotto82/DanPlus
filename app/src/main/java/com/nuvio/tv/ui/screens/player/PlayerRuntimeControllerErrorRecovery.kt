package com.nuvio.tv.ui.screens.player
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.player.AutoPlaySelection
import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.cinemaRuntimeReady
import com.nuvio.tv.core.player.cinemaSameFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.nuvio.tv.core.player.FilmCutPolicy
import com.nuvio.tv.core.player.FilmCutFallbackPolicy
import com.nuvio.tv.core.player.FilmCutTimelineEvidence
import com.nuvio.tv.core.player.filmCutEvidence
import com.nuvio.tv.data.local.InternalPlayerEngine

import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.logging.redactLinksForLog
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import com.nuvio.tv.R
import com.nuvio.tv.core.util.findCause
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.iec.LiveDirectAudioPlayback
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MAX_STARTUP_AUTO_RETRIES = 2
private const val MAX_AUTO_RETRIES = 2
private const val FAILOVER_SOURCE_LIST_POLL_MS = 250L

// Ceiling on TOTAL automatic recoveries for one stream URL, across
// every fallback ladder combined (DV modes, safe audio, PCM, timeout, NPE, 416,
// engine failover, dead-source, auto-retry). Each ladder is individually
// bounded, but chained they can loop a dead decoder pipeline for minutes
// (about 40 s per cycle on a large moov-at-tail MP4). Five covers the
// deepest legitimate chain while bounding the pathological case.
private const val MAX_TOTAL_AUTO_RECOVERIES_PER_STREAM = 5
private const val RETRY_DELAY_MS = 1_500L
private const val STABLE_PROGRESS_RESET_DELAY_MS = 5_000L
private const val VC1_DECODER_RETRY_DELAY_MS = 1_500L

internal fun PlayerRuntimeController.showRecoveryOverlay() {
    _uiState.update { state ->
        state.copy(
            error = null,
            isBuffering = true,
            showLoadingOverlay = true,
            loadingMessage = context.getString(R.string.player_loading_buffering),
            showPauseOverlay = false
        )
    }
}

internal fun PlayerRuntimeController.attemptStartupRecovery(
    error: PlaybackException,
    detailedError: String
): Boolean {
    if (Vc1VideoFormatHeuristics.isVc1PlaybackFailure(
            error,
            currentVideoTrackIsLikelyVc1,
            _uiState.value.currentStreamName ?: streamName
        )
    ) {
        return false
    }
    if (hasRenderedFirstFrame) return false
    if (!isRetryablePlaybackError(error)) return false
    if (startupRetryCount >= MAX_STARTUP_AUTO_RETRIES) return false

    val paused = pausedByUser
    val attempt = startupRetryCount
    startupRetryCount++

    Log.w(
        PlayerRuntimeController.TAG,
        "Startup recovery ${attempt + 1}/$MAX_STARTUP_AUTO_RETRIES after ${RETRY_DELAY_MS}ms for: ${detailedError.redactLinksForLog()}"
    )

    errorRetryJob?.cancel()
    errorRetryJob = scope.launch {
        _uiState.update {
            it.copy(
                error = null,
                isBuffering = true,
                showLoadingOverlay = it.loadingOverlayEnabled,
                loadingMessage = context.getString(R.string.player_loading_buffering),
                showPauseOverlay = false
            )
        }

        delay(RETRY_DELAY_MS)

        releasePlayer(flushPlaybackState = false)
        reinitializeCurrentStream(startPaused = paused)
    }
    return true
}

/**
 * Determines whether the given [PlaybackException] is transient and worth retrying.
 *
 * Retryable errors include source/IO errors, parsing glitches, and unexpected runtime
 * exceptions that commonly occur after pause/resume or seek on flaky streams.
 * Decoder-init and DRM errors are considered fatal.
 */
internal fun isRetryablePlaybackError(error: PlaybackException): Boolean {
    return when (error.errorCode) {
        // --- Source / IO errors (the 2xxx range) ---
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, -> true

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> {
            val httpCause = error.findCause<HttpDataSource.InvalidResponseCodeException>()
            if (httpCause != null) {
                !isPermanentHttpStatus(httpCause.responseCode)
            } else {
                true
            }
        }
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,

        // --- Decoder errors (often transient after pause/resume on some hardware) ---
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> true

        // --- Behind-the-scenes / unexpected errors (often IllegalStateException / NPE) ---
        PlaybackException.ERROR_CODE_UNSPECIFIED -> {
            val cause = error.cause
            cause is IllegalStateException || cause is NullPointerException
        }

        else -> false
    }
}

/** HTTP statuses a retry of the same request gets again, so retrying only delays the error. */
internal fun isPermanentHttpStatus(code: Int): Boolean =
    code == 400 || code == 401 || code == 403 || code == 404 || code == 410

/**
 * Audio-track failures that the safe-audio → audio-disabled fallback ladder can recover from.
 *
 * - [PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED] (5001): the AudioTrack could not be
 *   created (e.g. the requested passthrough/offload encoding is not actually accepted by the sink).
 * - [PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED] (5002): a write to the AudioTrack
 *   failed, most commonly with `AudioTrack.ERROR_DEAD_OBJECT` (-6) when an HDMI/audio-route
 *   renegotiation invalidates an E-AC-3/AC-3 passthrough or offload track mid-playback.
 *
 * Both are remedied by re-selecting audio with tunneling/passthrough off and the channel count
 * constrained to the device's capabilities (safe-audio mode), or by dropping audio entirely — so
 * a write failure must take the same recovery path as an init failure rather than landing on the
 * fatal error screen.
 *
 * [combinedMessage] is the concatenated exception/cause messages; the string checks are a safety
 * net for devices that surface the same failure under a generic error code.
 */
internal fun isAudioTrackFailure(errorCode: Int, combinedMessage: String): Boolean {
    if (errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return true
    if (errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) return true
    return combinedMessage.contains("audiotrack init failed", ignoreCase = true) ||
        combinedMessage.contains("audiotrack write failed", ignoreCase = true)
}

/**
 * A runtime check that tripped in the audio output path (audio renderer, audio sink or the IEC
 * engine). Video fallbacks such as dropping Dolby Vision cannot cure it. Read from the failing
 * renderer's format when there is one, otherwise from the cause's stack. media3 class names
 * survive minification and every audio output stack passes through them; the app's own iec
 * package only shows by name in debug builds.
 */
internal fun isAudioOutputRuntimeFailure(
    errorCode: Int,
    rendererSampleMimeType: String?,
    cause: Throwable?
): Boolean {
    if (errorCode != PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK) return false
    if (rendererSampleMimeType != null) return MimeTypes.isAudio(rendererSampleMimeType)
    return generateSequence(cause) { it.cause }.take(8).any { throwable ->
        throwable.stackTrace.any { frame -> isAudioOutputFrame(frame.className) }
    }
}

private fun isAudioOutputFrame(className: String): Boolean =
    className.startsWith("androidx.media3.exoplayer.audio.") ||
        className.startsWith("com.nuvio.tv.ui.screens.player.iec.")

/**
 * The first audio rung turns the app's own IEC output off, when the failing player sent the
 * current TrueHD or DTS-HD track through it. A known failing format must be one of those too.
 */
internal fun iecOffRungApplies(audioPathFailure: Boolean, iecInvolved: Boolean, failingMimeType: String?): Boolean =
    audioPathFailure && iecInvolved &&
        (failingMimeType == null || PassthroughWaterLevelPacer.isHbrMime(failingMimeType))

internal const val IEC_FAILURES_BEFORE_OFF = 2

/**
 * Counts an own IEC output failure for [url]. The first one only lets the film carry on through
 * the normal output, the next rebuild tries IEC again; a second one keeps the stream off IEC.
 * Returns the failure count for the stream.
 */
internal fun noteIecFailure(strikes: MutableMap<String, Int>, iecOff: MutableSet<String>, url: String): Int {
    val count = (strikes[url] ?: 0) + 1
    strikes[url] = count
    if (count >= IEC_FAILURES_BEFORE_OFF) iecOff.add(url)
    return count
}

internal fun PlayerRuntimeController.onOwnIecOutputFailed() {
    val url = currentStreamUrl
    val nowMs = SystemClock.elapsedRealtime()
    if (IecFailureReturn.forgetsEarlierFailure(iecLastFailureMs[url], nowMs)) iecFailureStrikes.remove(url)
    iecLastFailureMs[url] = nowMs
    val count = noteIecFailure(iecFailureStrikes, iecOffStreamUrls, url)
    Log.i(
        PlayerRuntimeController.TAG,
        if (url in iecOffStreamUrls) {
            "IEC_OFF_FOR_STREAM: own IEC output failed $count times host=${url.safeHost()}"
        } else {
            "IEC_FAILURE_NOTED: own IEC output failed once, tried again on the next rebuild host=${url.safeHost()}"
        }
    )
    val player = _exoPlayer
    val mimeType = player?.audioFormat?.sampleMimeType
    if (IecFailureReturn.retriesAfter(count, mimeType)) {
        startIecFailureReturnChecks()
    } else if (player != null && url in iecOffStreamUrls && decodeStreamAfterIecFailure(mimeType)) {
        scheduleDeferredPlayerReinitialize(fromPositionMs = player.currentPosition)
    }
}

internal fun PlayerRuntimeController.retryCurrentStreamWithoutIec(
    fromPositionMs: Long,
    failingMimeType: String? = null
) {
    iecOffStreamUrls.add(currentStreamUrl)
    Log.i(
        PlayerRuntimeController.TAG,
        "IEC_OFF_AUDIO_FALLBACK: rebuilding without IEC output host=${currentStreamUrl.safeHost()}"
    )
    decodeStreamAfterIecFailure(failingMimeType ?: _exoPlayer?.audioFormat?.sampleMimeType)
    scheduleDeferredPlayerReinitialize(fromPositionMs = fromPositionMs)
}

internal fun isStuckBufferingWatchdog(errorCode: Int, combinedMessage: String): Boolean {
    if (errorCode != PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK) return false
    return combinedMessage.contains("stuck buffering and not loading", ignoreCase = true)
}

internal fun httpStatusExplanation(context: android.content.Context, code: Int): String {
    return when (code) {
        401, 410 -> context.getString(com.nuvio.tv.R.string.player_error_stream_expired)
        404 -> context.getString(com.nuvio.tv.R.string.player_error_stream_removed)
        429 -> context.getString(com.nuvio.tv.R.string.player_error_stream_rate_limited)
        in 500..599 -> context.getString(com.nuvio.tv.R.string.player_error_stream_unavailable)
        in 400..499 -> context.getString(com.nuvio.tv.R.string.player_error_stream_blocked)
        else -> ""
    }
}

internal fun PlaybackException.findInvalidResponseCodeException(): HttpDataSource.InvalidResponseCodeException? {
    var current: Throwable? = cause
    while (current != null) {
        if (current is HttpDataSource.InvalidResponseCodeException) return current
        current = current.cause
    }
    return null
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlaybackException.toDisplayMessage(context: android.content.Context): String {
    val responseException = findInvalidResponseCodeException()
    if (responseException != null) {
        val code = responseException.responseCode
        val statusText = responseException.responseMessage?.takeIf { it.isNotBlank() }
        val providerHint = httpStatusExplanation(context, code)
        return buildString {
            append("HTTP $code")
            statusText?.let { append(" $it") }
            append(" [$errorCodeName]")
            append(providerHint)
        }
    }

    // Check for unrecognized format (provider returned non-video content)
    val isUnrecognizedFormat = findCause<androidx.media3.exoplayer.source.UnrecognizedInputFormatException>() != null
    if (isUnrecognizedFormat) {
        return context.getString(com.nuvio.tv.R.string.player_error_source_invalid_content, errorCodeName)
    }

    val decoderInit = findCause<MediaCodecRenderer.DecoderInitializationException>()
    if (decoderInit != null) {
        val decoderMessage = decoderInit.message?.trim()?.takeIf { it.isNotBlank() }
            ?: decoderInit.diagnosticInfo?.trim()?.takeIf { it.isNotBlank() }
        return if (decoderMessage != null) {
            "$decoderMessage [$errorCodeName]"
        } else {
            errorCodeName
        }
    }

    val meaningfulMessage = findMostRelevantCauseMessage() ?: cause?.message ?: message
    return if (meaningfulMessage != null) {
        "$meaningfulMessage [$errorCodeName]"
    } else {
        errorCodeName
    }
}

internal fun Throwable.toDisplayMessage(context: android.content.Context, fallback: String? = null): String {
    val meaningfulMessage = findMostRelevantCauseMessage()
    return meaningfulMessage
        ?: message?.takeIf { it.isNotBlank() }
        ?: fallback
        ?: context.getString(com.nuvio.tv.R.string.player_error_playback_fallback)
}

private fun Throwable.findMostRelevantCauseMessage(): String? {
    val candidates = buildList {
        var current: Throwable? = this@findMostRelevantCauseMessage
        while (current != null) {
            current.message
                ?.trim()
                ?.takeIf {
                    it.isNotBlank() &&
                        !it.equals("Playback error", ignoreCase = true) &&
                        !it.equals("Source error", ignoreCase = true) &&
                        !it.equals("Unexpected runtime error", ignoreCase = true)
                }
                ?.let(::add)
            current = current.cause
        }
    }
    return candidates.firstOrNull()
}

/**
 * Attempts an automatic retry of the current stream, preserving the playback position.
 *
 * The first retry re-prepares the current player, and the second retry fully rebuilds it,
 * so recovery stays on the loading overlay until playback succeeds or finally fails.
 *
 * Returns `true` if a retry was scheduled, `false` if the error should be shown to the user.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.attemptAutoRetry(
    error: PlaybackException,
    detailedError: String
): Boolean {
    if (Vc1VideoFormatHeuristics.isVc1PlaybackFailure(
            error,
            currentVideoTrackIsLikelyVc1,
            _uiState.value.currentStreamName ?: streamName
        )
    ) {
        return false
    }
    if (!isRetryablePlaybackError(error)) return false
    // Dead URLs (non-media body, 404/410) never benefit from same-URL retries;
    // they are handled by attemptDeadSourceFailover before this is reached.
    if (isDeadSourcePlaybackError(error)) return false
    if (errorRetryCount >= MAX_AUTO_RETRIES) return false
    if (RateLimitStartGiveUp.skipsPlayerRetry(
            httpStatus = error.findInvalidResponseCodeException()?.responseCode,
            firstFrameRendered = hasRenderedFirstFrame,
            mediaBytesRead = PlaybackByteCounter.mediaBytesFor(currentStreamUrl)
        )
    ) {
        Log.w(PlayerRuntimeController.TAG, "429 since the start with no media bytes; no player retry for host=${currentStreamUrl.safeHost()}")
        return false
    }

    val paused = pausedByUser
    val attempt = errorRetryCount
    errorRetryCount++

    Log.w(
        PlayerRuntimeController.TAG,
        "Auto-retry ${attempt + 1}/$MAX_AUTO_RETRIES after ${RETRY_DELAY_MS}ms for: ${detailedError.redactLinksForLog()}"
    )

    // Capture the current position so we can resume after re-init.
    val savedPosition = _exoPlayer?.currentPosition?.takeIf { it > 0L } ?: 0L
    val isFirstAttempt = attempt == 0

    errorRetryJob?.cancel()
    errorRetryJob = scope.launch {
        _uiState.update {
            it.copy(
                error = null,
                showLoadingOverlay = if (isFirstAttempt) false else it.loadingOverlayEnabled,
                showPauseOverlay = false
            )
        }

        delay(RETRY_DELAY_MS)

        if (isFirstAttempt) {
            // Lightweight recovery: re-prepare the same source without destroying the player.
            val player = _exoPlayer
            if (player != null) {
                if (savedPosition > 0L) {
                    player.seekTo((savedPosition - 1).coerceAtLeast(0L))
                }
                player.prepare()
                // Only resume playback if the user hadn't paused.
                player.playWhenReady = !paused
            } else {
                releasePlayer(flushPlaybackState = false)
                if (savedPosition > 0L) {
                    _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
                }
                reinitializeCurrentStream(startPaused = paused)
            }
        } else {
            // Full teardown — clears any corrupt decoder/internal state.
            releasePlayer(flushPlaybackState = false)
            if (savedPosition > 0L) {
                _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
            }
            reinitializeCurrentStream(startPaused = paused)
        }
    }
    return true
}

internal fun PlayerRuntimeController.markAudioPcmFallbackTried() {
    hasTriedAudioPcmFallback = true
    pendingAudioPcmFallbackRebuild = true
}

/**
 * Resets the retry counter. Call this whenever playback enters a healthy state
 * (first frame rendered, or user-initiated retry). The automatic source-switch
 * count is not part of it: that only restarts on a manual source pick, an
 * episode change or a manual retry.
 */
internal fun PlayerRuntimeController.resetErrorRetryState() {
    startupRetryCount = 0
    errorRetryCount = 0
    hasRetriedAfterMimeOverrideClear = false
    parsingErrorProbeAttempted = false
    pendingAudioPcmFallbackRebuild = false
    errorRetryJob?.cancel()
    errorRetryJob = null
}

internal fun PlayerRuntimeController.scheduleStableProgressReset() {
    stableProgressResetJob?.cancel()
    stableProgressResetJob = scope.launch {
        val playingSinceMs = android.os.SystemClock.elapsedRealtime()
        val player = _exoPlayer ?: return@launch
        val playingPositionMs = player.currentPosition
        delay(STABLE_PROGRESS_RESET_DELAY_MS)
        if (_exoPlayer === player && player.playbackState == Player.STATE_READY && player.isPlaying) {
            if (tunneledFirstFrameAssumed && feedbackOwnerCurrent() &&
                PlayerStartupPlaybackPolicy.acceptsRecoveryFrame(hasRenderedFirstFrame, true,
                    isPlaceholderPlayback(), player.duration, player.currentPosition > playingPositionMs)) {
                val recovering = sourceFailoverWindow != null
                tunneledFirstFrameAssumed = false
                sourceSwitchStartPositionMs = null
                finishSourceFailover()
                if (recovering) _uiState.update { it.copy(showLoadingOverlay = false, loadingMessage = null) }
            }
            resetErrorRetryState()
            delay(PlaybackRecoveryGate.AUDIO_RETRY_STABLE_RESET_MS - STABLE_PROGRESS_RESET_DELAY_MS)
            if (_exoPlayer === player && player.playbackState == Player.STATE_READY && player.isPlaying) {
                autoRecoveryCountForCurrentStream = 0
            }
            if (_exoPlayer === player && player.playbackState == Player.STATE_READY && player.isPlaying &&
                playbackRecoveryGate.noteStablePlayback(playingSinceMs, android.os.SystemClock.elapsedRealtime())
            ) {
                Log.i(PlayerRuntimeController.TAG, "AUDIO_BITSTREAM_RETRY_RESET after stable playback")
            }
        }
    }
}

internal fun PlayerRuntimeController.cancelStableProgressReset() {
    stableProgressResetJob?.cancel()
    stableProgressResetJob = null
}

internal fun PlayerRuntimeController.refreshStableProgressResetGate() {
    if (!hasRenderedFirstFrame) return
    val player = _exoPlayer ?: return
    val healthy = player.playbackState == Player.STATE_READY && player.isPlaying
    if (healthy) {
        if (stableProgressResetJob?.isActive != true) {
            scheduleStableProgressReset()
        }
    } else {
        cancelStableProgressReset()
    }
}

/**
 * Silent PCM audio fallback for ERROR_CODE_AUDIO_TRACK_INIT_FAILED (5001).
 *
 * When the decoder is set to EXTENSION_RENDERER_MODE_ON (decoderPriority == 1,
 * the default) and tunneling is NOT active, audio passthrough may fail on certain devices/formats.
 * Instead of tearing down and re-building the entire player, we apply an
 * imperceptible speed change (1.00001×) which forces ExoPlayer to decode audio
 * through the software PCM pipeline — identical to what happens when the user
 * manually changes playback speed.
 *
 * This is a one-shot attempt per stream; if it fails again the normal retry
 * logic takes over.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.tryAudioTrackPcmFallback(
    error: PlaybackException
): Boolean {
    if (error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return false
    if (!audioTrackPcmFallbackAvailable()) return false

    markAudioPcmFallbackTried()

    val player = _exoPlayer ?: return false
    val savedPosition = player.currentPosition.takeIf { it > 0L } ?: 0L
    val paused = pausedByUser

    Log.d(PlayerRuntimeController.TAG, "Audio track init failed (5001) — rebuilding player with PCM forcing, position=${savedPosition}ms")
    showRecoveryOverlay()

    errorRetryJob?.cancel()
    errorRetryJob = scope.launch {
        releasePlayer(flushPlaybackState = false)
        if (savedPosition > 0L) {
            _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
        }
        reinitializeCurrentStream(startPaused = paused)
    }

    return true
}

internal fun PlayerRuntimeController.audioTrackPcmFallbackAvailable(): Boolean =
    !hasTriedAudioPcmFallback &&
        cachedDecoderPriority == 1 && // Only for EXTENSION_RENDERER_MODE_ON
        !_uiState.value.tunnelingEnabled

/** Bounded retry of a verified bitstream sink configuration; delays are policy, not a root-cause claim. */
internal fun PlayerRuntimeController.tryBitstreamAudioTrackSameConfigRetry(error: PlaybackException): Boolean {
    if (error.errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return false
    if (hasTriedAudioPcmFallback) return false
    val mime = failedAudioTrackInputFormat(error)?.sampleMimeType
    if (AudioTrackRejectionLog.labelForMime(mime) == null || currentAudioPassthroughPolicy?.deniesPassthrough(mime) != false) return false
    val pcmFallbackAvailable = audioTrackPcmFallbackAvailable()
    val reading = if (pcmFallbackAvailable) bitstreamOutputReading(error) else null
    if (reading != null && CompressedOutputCheck.skipSameConfigRetry(
            pcmFallbackAvailable = pcmFallbackAvailable,
            refusedListedLive = reading.refusedListedLive,
            ownTrackMayHold = CompressedOutputCheck.ownTrackMayHoldOutput(
                LiveDirectAudioPlayback.ownTrackOpen(),
                LiveDirectAudioPlayback.msSinceOwnTrackClosed()
            ),
            companionOpened = reading.companionOpened
        )
    ) {
        Log.w(PlayerRuntimeController.TAG, "AUDIO_BITSTREAM_RETRY skipped: bitstream output unavailable, decoding to PCM")
        return false
    }
    val player = _exoPlayer ?: return false
    if (!playbackRecoveryGate.canRetryAudio()) return false
    if (!consumeAutoRecoveryBudget("bitstream initialization retry")) return false
    val delayMs = playbackRecoveryGate.nextAudioDelayMs() ?: return false
    Log.w(PlayerRuntimeController.TAG, "AUDIO_BITSTREAM_RETRY delayMs=$delayMs")
    scheduleOwnedPlaybackRecovery(
        player.currentPosition,
        delayMs,
        awaitOutputFor = PassthroughOutputReturn.encodingOf(failedAudioTrackInputFormat(error))
    )
    return true
}

/**
 * Some VC-1 hardware decoders (Amlogic) refuse to start while any other video decoder is still alive, for
 * example a trailer or the previous title being released. One delayed retry per stream.
 */
internal fun PlayerRuntimeController.tryVc1DecoderStartRetry(error: PlaybackException): Boolean {
    if (error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) return false
    val initFailure = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException>()
        .firstOrNull()
    // No VC-1 decoder on this device at all: nothing to wait for.
    if (initFailure != null && initFailure.codecInfo == null) return false
    val player = _exoPlayer ?: return false
    if (!vc1DecoderRetryStreamUrls.add(currentStreamUrl)) return false
    if (!consumeAutoRecoveryBudget("VC-1 decoder start retry")) return false
    Log.w(PlayerRuntimeController.TAG, "VC1_DECODER_RETRY delayMs=$VC1_DECODER_RETRY_DELAY_MS")
    scheduleOwnedPlaybackRecovery(player.currentPosition, VC1_DECODER_RETRY_DELAY_MS)
    return true
}

/**
 * The learned-rejection entry for a refused open, or null when it must not be learned:
 * a same-configuration retry is already scheduled, or the failure is not a bitstream open.
 */
internal fun audioRejectionToStash(
    errorCode: Int,
    retryScheduled: Boolean,
    failingMime: String?,
    routeKey: String?
): String? {
    if (retryScheduled) return null
    if (errorCode != PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED) return null
    val group = com.nuvio.tv.core.player.AudioPassthroughPolicy.groupOf(failingMime) ?: return null
    if (routeKey == null) return null
    return AudioRejectionLedger.entry(routeKey, group)
}

internal fun PlayerRuntimeController.retryCurrentStreamWithoutNativeFel(fromPositionMs: Long) {
    if (!consumeAutoRecoveryBudget("native FEL fallback")) {
        _uiState.update { it.copy(error = "Native FEL recovery budget exhausted", showLoadingOverlay = false) }
        return
    }
    scheduleOwnedPlaybackRecovery(fromPositionMs, 0L)
}

/** Snapshot identity before releasing. A LAZY job is assigned before it can run on Main.immediate. */
internal fun PlayerRuntimeController.scheduleOwnedPlaybackRecovery(
    positionMs: Long,
    delayMs: Long,
    awaitOutputFor: Int? = null,
    restoreLiveSelection: Boolean = false
) {
    val url = currentStreamUrl
    val headers = currentHeaders.toMap()
    val generation = playbackRecoveryGate.generation
    var route = runCatching { AudioOutputRouteDetector.detect(context)?.key }.getOrNull()
    val paused = pausedByUser
    val position = _uiState.value.pendingSeekPosition ?: positionMs.coerceAtLeast(0L)
    // The track that plays is kept: a restored choice is cleared once it matched, so it is not always remembered.
    val playingAudio = _uiState.value.audioTracks.firstOrNull { it.isSelected }
    val trackSnapshot = if (restoreLiveSelection) {
        val state = _uiState.value
        val addon = state.selectedAddonSubtitle
        val embedded = state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)
        val saved = currentTrackPreferenceForPersistence()
        val activeSubtitle = when {
            addon != null -> PlayerRuntimeController.RememberedSubtitleSelection.Addon(
                addon.id, addon.url, PlayerSubtitleUtils.normalizeLanguageCode(addon.lang), addon.addonName
            )
            embedded != null -> PlayerRuntimeController.RememberedSubtitleSelection.Internal(
                PlayerRuntimeController.RememberedTrackSelection(
                    embedded.language, embedded.name, embedded.trackId, isForcedHint = embedded.isForced
                )
            )
            else -> PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        }
        saved.copy(subtitle = activeSubtitle)
    } else rememberedTrackPreference ?: persistedTrackPreference
    val preference = trackSnapshot.let { base ->
        if (playingAudio == null) base else (base ?: currentTrackPreferenceForPersistence()).copy(
            audio = PlayerRuntimeController.RememberedTrackSelection(
                language = playingAudio.language,
                name = playingAudio.name,
                trackId = playingAudio.trackId
            )
        )
    }
    cancelFirstFrameWatchdog()
    cancelTunnelAvSyncWatchdog()
    cancelStallWatchdog()
    cancelStartupWatchdog()
    pendingResumeProgress = null
    showRecoveryOverlay()
    playbackRecoveryJob?.cancel()
    val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        kotlinx.coroutines.yield()
        if (!playbackRecoveryGate.isCurrent(generation, url, headers)) return@launch
        if (restoreLiveSelection && (pausedByUser || isInBackground || _exoPlayer?.playWhenReady != true ||
                _exoPlayer?.playbackState != Player.STATE_BUFFERING || _uiState.value.pendingSeekPosition != null)) {
            playbackRecoveryJob = null
            _uiState.update { it.copy(showLoadingOverlay = false) }
            return@launch
        }
        releasePlayer(flushPlaybackState = false, preserveRecovery = true)
        delay(delayMs)
        if (!playbackRecoveryGate.isCurrent(generation, url, headers) || currentStreamUrl != url || currentHeaders != headers) return@launch
        if (awaitOutputFor != null) {
            val waited = awaitAudioOutputForRetry(awaitOutputFor) {
                playbackRecoveryGate.isCurrent(generation, url, headers)
            } ?: return@launch
            if (waited) route = runCatching { AudioOutputRouteDetector.detect(context)?.key }.getOrNull()
        }
        if (runCatching { AudioOutputRouteDetector.detect(context)?.key }.getOrNull() != route) {
            _uiState.update { it.copy(error = "Audio output changed during recovery. Start playback again.", showLoadingOverlay = false) }
            return@launch
        }
        if (preference != null) pendingEngineSwitchTrackPreference = PlayerRuntimeController.PendingEngineSwitchTrackPreference(
            streamUrl = url, preference = preference, sourceEngine = InternalPlayerEngine.EXOPLAYER
        )
        _uiState.update { it.copy(pendingSeekPosition = position, error = null) }
        playbackRecoveryJob = null
        initializePlayer(url, headers, startPaused = paused || pausedByUser)
    }
    playbackRecoveryJob = job
    job.start()
}

/**
 * Waits until the audio output is back before a refused bitstream open of [encoding] is retried.
 * Without this, a refusal while HDMI is unplugged (TV on another input) rebuilds the player
 * with PCM-only capabilities. Returns whether it had to wait, or null when the recovery became
 * stale while waiting.
 */
internal suspend fun PlayerRuntimeController.awaitAudioOutputForRetry(
    encoding: Int,
    stillCurrent: () -> Boolean
): Boolean? {
    val startedMs = SystemClock.elapsedRealtime()
    var logged = false
    while (true) {
        if (!stillCurrent()) return null
        val routeKey = runCatching { AudioOutputRouteDetector.detect(context)?.key }.getOrNull()
        val ready = PassthroughOutputReturn.outputReadyForRetry(
            live = PassthroughOutputReturn.liveEncodings(context),
            routeIsHdmi = PassthroughOutputReturn.isHdmiRoute(routeKey)
        )
        val waitedMs = SystemClock.elapsedRealtime() - startedMs
        if (PassthroughOutputReturn.retryMayProceed(ready, waitedMs)) {
            if (logged) {
                Log.i(PlayerRuntimeController.TAG, "AUDIO_BITSTREAM_RETRY output back after ${waitedMs}ms ready=$ready route=$routeKey")
            }
            return logged
        }
        if (!logged) {
            Log.w(PlayerRuntimeController.TAG, "AUDIO_BITSTREAM_RETRY waiting for audio output encoding=$encoding route=$routeKey")
            logged = true
        }
        delay(PassthroughOutputReturn.POLL_MS)
    }
}

/**
 * FFmpeg-preferred rebuild for ERROR_CODE_DECODER_INIT_FAILED (4001) on an audio
 * renderer whose failing format belongs to a policy-denied group.
 *
 * A hybrid track (e.g. DTS-HD MA in Matroska) is selected under its base MIME
 * (audio/vnd.dts), then upgrades mid-stream to the denied MIME
 * (audio/vnd.dts.hd), leaving the selected renderer without a decoder. media3
 * never remaps a track mid-stream, so a plain retry fails the same way.
 * Preferring FFmpeg audio makes it win the tie for the whole family.
 *
 * While active (this stream only) FFmpeg decodes every audio format it
 * supports, so a track that could have passed through plays as PCM.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.tryDeniedAudioFfmpegFallback(
    error: PlaybackException
): Boolean {
    if (error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) return false
    if (currentStreamUrl in preferFfmpegAudioStreamUrls) return false
    if (cachedDecoderPriority == 0) return false // No FFmpeg renderer without extensions.
    val failingMime = (error as? androidx.media3.exoplayer.ExoPlaybackException)
        ?.rendererFormat?.sampleMimeType
    if (failingMime == null || !androidx.media3.common.MimeTypes.isAudio(failingMime)) return false
    val policy = currentAudioPassthroughPolicy ?: return false
    if (!policy.deniesPassthrough(failingMime)) return false

    preferFfmpegAudioStreamUrls.add(currentStreamUrl)

    val paused = pausedByUser
    val savedPosition = _exoPlayer?.currentPosition?.takeIf { it > 0L } ?: 0L

    Log.d(
        PlayerRuntimeController.TAG,
        "Decoder init failed (4001) on policy-denied audio $failingMime - retrying with FFmpeg audio preferred, position=${savedPosition}ms"
    )

    resetErrorRetryState()

    errorRetryJob = scope.launch {
        showRecoveryOverlay()

        releasePlayer(flushPlaybackState = false)
        if (savedPosition > 0L) {
            _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
        }
        initializePlayer(currentStreamUrl, currentHeaders, startPaused = paused)
    }
    return true
}

/**
 * Takes the next step of [PlayerAudioFallbackPolicy] for an audio failure on the current stream.
 * Returns false once every step is in force, so the caller falls through to the rest of the chain.
 */
internal fun PlayerRuntimeController.tryNextAudioFallbackStep(positionMs: Long): Boolean {
    val step = PlayerAudioFallbackPolicy.nextStep(
        safeAudioActive = isSafeAudioModeActiveForCurrentPlayback,
        pcmForced = hasTriedAudioPcmFallback,
        audioDisabled = isAudioDisabledForCurrentPlayback
    ) ?: return false
    when (step) {
        PlayerAudioFallbackPolicy.Step.SAFE_AUDIO -> {
            safeAudioForcedStreamUrls.add(currentStreamUrl)
            retryCurrentStreamWithSafeAudioFallback(positionMs)
        }
        PlayerAudioFallbackPolicy.Step.FORCE_PCM -> {
            markAudioPcmFallbackTried()
            retryCurrentStreamWithSafeAudioFallback(positionMs)
        }
        PlayerAudioFallbackPolicy.Step.DISABLE_AUDIO -> {
            pendingAudioPcmFallbackRebuild = true
            audioDisabledForcedStreamUrls.add(currentStreamUrl)
            retryCurrentStreamWithAudioDisabled(positionMs)
        }
    }
    return true
}

/**
 * DV7-to-HEVC decoder fallback for ERROR_CODE_DECODER_INIT_FAILED (4003).
 *
 * When decoderPriority == 1 (EXTENSION_RENDERER_MODE_ON) and the decoder
 * fails to initialise, this is often caused by Dolby Vision profile 7
 * content on devices without a DV decoder.  Enabling the DV7-to-HEVC
 * mapping allows the HEVC decoder to handle the stream instead.
 *
 * Unlike the PCM fallback this requires a full player rebuild because
 * the mapping is baked into the renderers factory at build time.
 * Tunneling state does not matter for this fallback.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.tryDv7HevcFallback(
    error: PlaybackException
): Boolean {
    if (error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) return false
    if (hasTriedDv7HevcFallback) return false
    if (cachedDecoderPriority != 1) return false
    // Skip if DV7-to-HEVC is already active — nothing more we can do.
    if (forceDv7ToHevc) return false

    hasTriedDv7HevcFallback = true
    forceDv7ToHevc = true

    val paused = pausedByUser
    val savedPosition = _exoPlayer?.currentPosition?.takeIf { it > 0L } ?: 0L

    Log.d(
        PlayerRuntimeController.TAG,
        "Decoder init failed (4003) — retrying with DV7-to-HEVC mapping, position=${savedPosition}ms"
    )

    resetErrorRetryState()

    // Show loading overlay with fallback info instead of error screen.
    errorRetryJob = scope.launch {
        showRecoveryOverlay()

        releasePlayer(flushPlaybackState = false)
        if (savedPosition > 0L) {
            _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
        }
        reinitializeCurrentStream(startPaused = paused)
    }
    return true
}

internal fun PlayerRuntimeController.tryParsingErrorProbeFallback(
    error: PlaybackException,
    detailedError: String,
    allowEngineFailover: Boolean,
    savedPosition: Long = 0L,
    paused: Boolean = pausedByUser
): Boolean {
    if (Vc1VideoFormatHeuristics.isVc1PlaybackFailure(
            error,
            currentVideoTrackIsLikelyVc1,
            _uiState.value.currentStreamName ?: streamName
        )
    ) {
        return false
    }
    val isSourceOrParsingError = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
        error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
        error.findCause<androidx.media3.exoplayer.source.UnrecognizedInputFormatException>() != null ||
        error.cause?.toString()?.contains("UnrecognizedInputFormatException") == true

    if (!isSourceOrParsingError) return false
    // Mid-play, the container already played for a
    // while under a known non-HLS mimeType - re-probing the format cannot help
    // (the data is corrupt, not the container label) and costs ~6s against the
    // NNTP engine. Skip the probe; the dispatcher's auto-retry and the mid-play
    // failover after the budget gate handle it. HLS (M3U8) still probes for
    // live-window recovery.
    if (hasRenderedFirstFrame &&
        currentStreamMimeType != null &&
        currentStreamMimeType != androidx.media3.common.MimeTypes.APPLICATION_M3U8
    ) {
        return false
    }
    if (parsingErrorProbeAttempted) return false
    parsingErrorProbeAttempted = true

    val previousMimeType = currentStreamMimeType
    Log.w(
        PlayerRuntimeController.TAG,
        "Source/parsing error [${error.errorCode}] detected (previous mimeType=$previousMimeType). " +
            "Probing stream format..."
    )

    errorRetryJob?.cancel()
    errorRetryJob = scope.launch {
        showRecoveryOverlay()
        val probedMime = PlayerMediaSourceFactory.probeNetworkMimeType(
            url = currentStreamUrl,
            headers = currentHeaders
        )

        if (probedMime != null && probedMime != previousMimeType) {
            Log.i(
                PlayerRuntimeController.TAG,
                "Stream probe resolved mimeType=$probedMime (was $previousMimeType). Retrying playback..."
            )
            currentStreamMimeType = probedMime
            currentStreamResponseHeaders = emptyMap()
            releasePlayer(flushPlaybackState = false)
            if (savedPosition > 0L) {
                _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
            }
            reinitializeCurrentStream(startPaused = paused)
        } else if (previousMimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8) {
            currentStreamMimeType = null
            currentStreamResponseHeaders = emptyMap()
            releasePlayer(flushPlaybackState = false)
            if (savedPosition > 0L) {
                _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
            }
            reinitializeCurrentStream(startPaused = paused)
        } else {
            // Dead-source rung: the probe failed to
            // name a better container, so a sniff-failure body (HTML page behind
            // HTTP 200, .rar/.zip payload) or HTTP 404/410 is permanent for this
            // URL. Advance to the next source instead of burning both same-URL
            // retries on a doomed link. Checked before the engine failover: a
            // dead URL is dead on either engine.
            if (isDeadSourcePlaybackError(error) && attemptDeadSourceFailover(error, detailedError)) {
                return@launch
            }
            if (maybeAutoSwitchInternalPlayerOnStartupError(detailedError = detailedError, allowEngineFailover = allowEngineFailover)) {
                return@launch
            }
            if (attemptAutoRetry(error, detailedError)) {
                return@launch
            }
            if (tryServerFallback(error)) {
                return@launch
            }
            if (isServerDirectPlay && advanceToNextLiveSource(detailedError)) {
                return@launch
            }
            val card = errorCardFor(error)
            val userFacingError = card?.message ?: error.toDisplayMessage(context)
            _uiState.update {
                it.copy(
                    error = userFacingError,
                    errorCard = card,
                    isBuffering = false,
                    showLoadingOverlay = false,
                    showPauseOverlay = false
                )
            }
        }
    }
    return true
}

/** @return true if a mimeType override was present and has been cleared. */
private fun PlayerRuntimeController.clearMimeOverrideForParsingError(error: PlaybackException): Boolean {
    if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
    ) {
        if (currentStreamMimeType != null) {
            Log.w(
                PlayerRuntimeController.TAG,
                "Parsing error [${error.errorCode}] detected with mimeType=$currentStreamMimeType. " +
                        "Clearing mimeType override for fallback."
            )
            currentStreamMimeType = null
            currentStreamResponseHeaders = emptyMap()
            return true
        }
    }
    return false
}

/**
 * Dead-source classification.
 *
 * A container-sniff failure where the content is NOT malformed media - media3's
 * [androidx.media3.exoplayer.source.UnrecognizedInputFormatException], surfaced as
 * ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED (3003) - means the body is not media at
 * all: an HTML error page behind HTTP 200, or a .rar/.zip payload from a torrent.
 * HTTP 404/410 are equally permanent for the URL. Same-URL retries only make the
 * user sit through doomed rebuild cycles.
 *
 * Deliberately NOT classified dead: timeouts and short 429s - auto-advancing on a
 * debrid rate limit (TorBox parallel-connection 429s are transient) would wrongly
 * burn perfectly good sources. A 429 naming a long wait is dead for that long.
 */
internal fun PlayerRuntimeController.isDeadSourcePlaybackError(error: PlaybackException): Boolean {
    if (isDeadSourceHttpError(error)) return true
    return error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
        error.findCause<androidx.media3.exoplayer.source.UnrecognizedInputFormatException>() != null
}

/**
 * The HTTP arm of the dead-source classification. 404/410 is certain-dead with
 * no probe value, so callers can advance without spending the
 * parsing-error probe on it.
 */
internal fun PlayerRuntimeController.isDeadSourceHttpError(error: PlaybackException): Boolean {
    val http = error.findInvalidResponseCodeException()
    return http != null && (http.responseCode == 404 || http.responseCode == 410 || longRefusalMs(http) != null)
}

/**
 * Handles a dead-source error: one narrowly-scoped same-URL retry if a mimeType
 * override was steering the extractor (the only genuinely recoverable sub-case),
 * otherwise use the same-addon recovery window. Returns false when recovery
 * cannot start, so the caller can surface the original playback error.
 */
internal fun PlayerRuntimeController.attemptDeadSourceFailover(
    error: PlaybackException,
    detailedError: String
): Boolean {
    if (hasRestrictedFilmCut) return false
    // The override is baked into the MediaItem, so only a FULL re-init applies the
    // clear - a bare prepare() retry cannot (which is why the old auto-retry's first
    // attempt never fixed this case). One full retry, then the URL is treated as dead.
    if (clearMimeOverrideForParsingError(error) && !hasRetriedAfterMimeOverrideClear) {
        hasRetriedAfterMimeOverrideClear = true
        val paused = pausedByUser
        val savedPosition = _exoPlayer?.currentPosition?.takeIf { it > 0L } ?: 0L
        Log.w(
            PlayerRuntimeController.TAG,
            "Dead-source check: mimeType override cleared; one full re-init (" +
                "${com.nuvio.tv.core.player.thumbnail.ConnectionLedger.app.inFlightNote(currentStreamUrl)}, " +
                "speed-up requests ${AutoSpeedup.requestsNow()}) for: ${detailedError.redactLinksForLog()}"
        )
        errorRetryJob?.cancel()
        errorRetryJob = scope.launch {
            _uiState.update {
                it.copy(error = null, showLoadingOverlay = it.loadingOverlayEnabled, showPauseOverlay = false)
            }
            delay(RETRY_DELAY_MS)
            releasePlayer(flushPlaybackState = false)
            if (savedPosition > 0L) {
                _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
            }
            initializePlayer(currentStreamUrl, currentHeaders, startPaused = paused)
        }
        return true
    }

    val serverKey = serverPlayback.session(currentStreamUrl)?.target?.key()
    if (ServerDeadAnswerRetry.shouldRetry(serverKey, isDeadSourceHttpError(error), serverDeadAnswerRetried)) {
        serverKey?.let { serverDeadAnswerRetried += it }
        val paused = pausedByUser
        val savedPosition = _exoPlayer?.currentPosition?.takeIf { it > 0L } ?: 0L
        Log.w(
            PlayerRuntimeController.TAG,
            "Dead-source check: media server answered ${error.findInvalidResponseCodeException()?.responseCode}; " +
                "asking it once more in ${ServerDeadAnswerRetry.WAIT_MS} ms"
        )
        errorRetryJob?.cancel()
        errorRetryJob = scope.launch {
            _uiState.update {
                it.copy(error = null, showLoadingOverlay = it.loadingOverlayEnabled, showPauseOverlay = false)
            }
            delay(ServerDeadAnswerRetry.WAIT_MS)
            releasePlayer(flushPlaybackState = false)
            if (savedPosition > 0L) {
                _uiState.update { it.copy(pendingSeekPosition = savedPosition) }
            }
            initializePlayer(currentStreamUrl, currentHeaders, startPaused = paused)
        }
        return true
    }

    val refusal = error.findInvalidResponseCodeException()?.let { longRefusalMs(it) }
    return advanceToNextLiveSource(
        if (refusal == null) detailedError
        else context.getString(com.nuvio.tv.R.string.player_source_rate_limited, ((refusal + 59_999L) / 60_000L).toInt()),
        allowAfterFirstFrame = true
    )
}

/** Continue only within the same playback request, profile and addon. */
internal fun PlayerRuntimeController.advanceToNextLiveSource(
    detailedError: String,
    slowSourceAddon: String? = null,
    stillWaitingForData: () -> Boolean = { true },
    allowAfterFirstFrame: Boolean = false,
    offerMpvOnExhaustion: Boolean = false
): Boolean {
    if (hasCinemaRoute) return advanceCinemaRuntimeSource(detailedError, slowSourceAddon, stillWaitingForData, allowAfterFirstFrame, offerMpvOnExhaustion)
    if (!sourceSelectedAutomatically || isInBackground || !feedbackOwnerCurrent()) return false
    if (debridResolveJob?.isActive == true) return false
    if (!allowAfterFirstFrame && hasPresentedPlayback) return false
    if (sourceFailoverJob?.isActive == true) return true

    val requestKey = currentSourceRequestKey() ?: return false
    val addon = currentAddonName?.takeIf(String::isNotBlank) ?: return false
    if (slowSourceAddon != null && slowSourceAddon != addon) return false
    val window = sourceFailoverWindow?.takeIf { it.matches(requestKey, profileId, addon) }
        ?: SourceFailoverWindow(requestKey, profileId, addon, SystemClock.elapsedRealtime()).also {
            sourceFailoverWindow = it
        }
    val failedUrl = currentStreamUrl
    val remainingMs = window.remainingMs(SystemClock.elapsedRealtime())
    if (remainingMs == 0L) return false

    window.positionMs = captureSourceSwitchPosition(window.positionMs)
    if (slowSourceAddon == null) markFailedSource(failedUrl)
    errorRetryJob?.cancel()
    errorRetryJob = null

    fun stillCurrent(): Boolean = feedbackOwnerCurrent() && sourceFailoverWindow === window &&
        window.matches(currentSourceRequestKey(), activeProfileId.value, currentAddonName) &&
        currentStreamUrl == failedUrl && sourceSelectedAutomatically && !isInBackground

    if (sourceFailoverTimeoutJob?.isActive != true) {
        sourceFailoverTimeoutJob = scope.launch {
            delay(remainingMs)
            if (feedbackOwnerCurrent() && sourceFailoverWindow === window &&
                window.matches(currentSourceRequestKey(), activeProfileId.value, currentAddonName)
            ) {
                sourceFailoverTimeoutJob = null
                sourceSwitchStartPositionMs = captureSourceSwitchPosition(window.positionMs)
                finishSourceFailover()
                stopSourceStreamSearch()
                stopServerPlayback()
                if (!offerManualAfterProviderNotice()) {
                    releasePlayer(flushPlaybackState = false)
                    surfaceSourceFailoverError(context.getString(R.string.player_source_recovery_timeout), offerMpvOnExhaustion)
                }
            }
        }
    }

    // LAZY keeps the owner registered even when the initial list is already complete.
    sourceFailoverJob = scope.launch(start = CoroutineStart.LAZY) {
        var candidate = nextFailoverSource(window)
        while (stillCurrent() && stillWaitingForData() && window.remainingMs(SystemClock.elapsedRealtime()) > 0L) {
            if (candidate == null) {
                if (sourceStreamsCacheRequestKey == requestKey && sourceStreamsFetchCompleted) break
                showSourceFailoverOverlay(context.getString(R.string.player_source_recovery_searching))
                if (sourceStreamsJob?.isActive != true) loadSourceStreams(forceRefresh = false)
                delay(FAILOVER_SOURCE_LIST_POLL_MS)
                candidate = nextFailoverSource(window)
                continue
            }

            val next = candidate
            SourceFailoverSelection.failoverKey(next)?.let(window.attemptedKeys::add)
            SourceFailoverSelection.debridKey(next)?.let(window.attemptedKeys::add)
            val name = next.getDisplayName().lineSequence().first().take(100)
            showSourceFailoverOverlay(context.getString(R.string.player_source_recovery_candidate, name))
            val resolved = prepareSourceForFailover(next)
            val preparationContext = currentCoroutineContext()
            if (!preparationContext.isActive || !stillCurrent() || !stillWaitingForData() ||
                window.remainingMs(SystemClock.elapsedRealtime()) == 0L
            ) {
                resolved?.takeIf { it.serverTarget != null }?.getStreamUrl()
                    ?.takeUnless { it == currentStreamUrl }?.let { serverPlayback.stop(it) }
                preparationContext.ensureActive()
                break
            }
            val resolvedUrl = resolved?.getStreamUrl()
            val address = SourceFailoverSelection.addressKey(resolvedUrl)
            if (resolved != null && address != null && matchesSessionLanguage(resolved) &&
                address != SourceFailoverSelection.addressKey(failedUrl) &&
                deadSourceStreamUrls.none { SourceFailoverSelection.addressKey(it) == address }
            ) {
                markFailedSource(failedUrl)
                if (serverPlayback.session(failedUrl) != null) stopServerPlayback()
                sourceFailoverJob = null
                switchToSourceStream(resolved, automatic = true, carriedPositionMs = window.positionMs)
                return@launch
            }

            if (resolved?.serverTarget != null && resolvedUrl != null && resolvedUrl != failedUrl) {
                serverPlayback.stop(resolvedUrl)
            }
            SourceFailoverSelection.failoverKey(next)?.let { deadSourceStreamUrls.add(it) }
            _uiState.update { it.copy(deadSourceStreamUrls = deadSourceStreamUrls.toSet()) }
            candidate = nextFailoverSource(window)
        }
        sourceFailoverJob = null
        if (!stillCurrent()) return@launch
        if (window.remainingMs(SystemClock.elapsedRealtime()) == 0L) return@launch // Timeout owner handles this.
        finishSourceFailover()
        if (stillWaitingForData()) {
            sourceSwitchStartPositionMs = captureSourceSwitchPosition(window.positionMs)
            stopSourceStreamSearch()
            stopServerPlayback()
            if (!offerManualAfterProviderNotice()) {
                releasePlayer(flushPlaybackState = false)
                surfaceSourceFailoverError(detailedError, offerMpvOnExhaustion)
            }
        }
    }
    sourceFailoverJob?.start()
    return true
}

/** Isolated recovery. Only ready links, no provider resolution, exact source and request identity. */
private fun PlayerRuntimeController.advanceCinemaRuntimeSource(
    error: String, slowAddon: String?, stillWaiting: () -> Boolean,
    allowAfterFirstFrame: Boolean, offerMpv: Boolean
): Boolean {
    val grant = cinemaGrant ?: return false
    val cinema = cinemaSettingsStore ?: return false
    if (!sourceSelectedAutomatically || !playbackProfileCurrent() || isInBackground ||
        grant.settings.fallback == CinemaFallback.MANUAL || debridResolveJob?.isActive == true ||
        episodeStreamsJob?.isActive == true ||
        (!allowAfterFirstFrame && hasPresentedPlayback) ||
        (slowAddon != null && slowAddon != currentAddonName)) return false
    if (sourceFailoverJob?.isActive == true) return true
    val request = currentSourceStreamsRequest() ?: return false
    val requestKey = currentSourceRequestKey() ?: return false
    val url = currentStreamUrl
    val video = currentVideoId
    val origin = cinemaRuntimeOrigin.current(video, url) ?: return false
    val generation = cinemaRuntimeOrigin.generation
    val attempted = cinemaRuntimeOrigin.attempted()
    if (attempted.size >= 3) return false
    val position = captureSourceSwitchPosition()
    val requireSameFile = hasPresentedPlayback || (position ?: 0L) > 0L
    val movie = request.type.equals("movie", ignoreCase = true)
    fun valid(): Boolean = playbackProfileCurrent() && sourceSelectedAutomatically && !isInBackground &&
        episodeStreamsJob?.isActive != true &&
        currentSourceRequestKey() == requestKey && currentStreamUrl == url && currentVideoId == video &&
        cinemaRuntimeOrigin.generation == generation && cinemaRuntimeOrigin.current(video, url) == origin && stillWaiting()
    fun pool(): List<Stream> = if (sourceStreamsCacheRequestKey != requestKey) emptyList() else
        _uiState.value.sourceAllStreams.filter { candidate ->
            cinemaRuntimeReady(candidate, request.season, request.episode) &&
                (!requireSameFile || cinemaSameFile(origin, candidate)) &&
                deadSourceStreamUrls.none { SourceFailoverSelection.addressKey(it) == SourceFailoverSelection.addressKey(candidate.getStreamUrl()) }
        }
    suspend fun rulesCurrent(): Boolean = withTimeoutOrNull(5_000L) {
        if (!valid()) return@withTimeoutOrNull false
        val config = cinema.automaticEntryPreferences(profileId)
        val prefs = debridSettingsDataStore.settingsForProfile(profileId).first().streamPreferences
        val player = playerSettingsDataStore.playerSettingsForProfile(profileId).first()
        val addons = streamAddonsFor(request.videoId).map { it.displayName }.toSet()
        valid() && config == grant.settings && prefs == grant.sourcePreferences &&
            grant.inputs == grant.inputs.copy(mode = player.streamAutoPlayMode, source = player.streamAutoPlaySource,
                regexPattern = player.streamAutoPlayRegex, selectedAddons = player.streamAutoPlaySelectedAddons,
                selectedPlugins = player.streamAutoPlaySelectedPlugins, installedAddonNames = addons)
    } == true
    val scopeKey = AutoPlaySelection.CinemaFallbackScope(profileId, grant.intent.profileRevision, generation)
    errorRetryJob?.cancel()
    errorRetryJob = null
    sourceFailoverJob = scope.launch(start = CoroutineStart.LAZY) {
        try {
            showSourceFailoverOverlay(context.getString(R.string.player_source_recovery_searching))
            if (sourceStreamsCacheRequestKey != requestKey || !sourceStreamsFetchCompleted) {
                loadSourceStreams(forceRefresh = false)
                withTimeoutOrNull(15_000L) {
                    while (valid() && !(sourceStreamsCacheRequestKey == requestKey && sourceStreamsFetchCompleted)) delay(250)
                }
            }
            if (!rulesCurrent() || sourceStreamsCacheRequestKey != requestKey || !sourceStreamsFetchCompleted) return@launch
            val candidate = if (grant.settings.fallback == CinemaFallback.ASK) {
                val offer = AutoPlaySelection.proposeCinemaFallback(scopeKey, pool(), origin, attempted,
                    grant.inputs, grant.sourcePreferences, grant.settings, request.season, request.episode, movie, 3)
                    ?: return@launch
                val answer = AutoPlaySelection.CinemaFallbackAnswer(offer)
                cinemaRuntimeAnswer = answer
                cinemaRuntimeOffer.value = offer
                val accepted = try { withTimeoutOrNull(30_000L) { answer.await() } == true }
                    finally { if (cinemaRuntimeAnswer === answer) cancelCinemaRuntimeOffer() }
                if (!accepted || !rulesCurrent()) return@launch
                AutoPlaySelection.confirmCinemaFallback(offer, true, scopeKey, pool(), origin, attempted,
                    grant.inputs, grant.sourcePreferences, grant.settings, request.season, request.episode, movie, 3)
            } else AutoPlaySelection.selectCinemaFallback(pool(), origin, attempted, grant.inputs,
                grant.sourcePreferences, grant.settings, request.season, request.episode, movie, 3)
            if (candidate == null || !rulesCurrent() || candidate !in pool() ||
                !matchesSessionLanguage(candidate) || !valid()) return@launch
            val resume = captureSourceSwitchPosition(position)
            if ((hasPresentedPlayback || (resume ?: 0L) > 0L) && !cinemaSameFile(origin, candidate)) return@launch
            currentCoroutineContext().ensureActive()
            if (!cinemaRuntimeOrigin.commitFallback(video, url, candidate)) return@launch
            _uiState.update { it.copy(sourceFailoverNotice = null) }
            markFailedSource(url)
            sourceFailoverJob = null
            val downgrade = AutoPlaySelection.cinemaResolutionDowngrade(origin, candidate, grant.sourcePreferences)
            switchToSourceStream(candidate, automatic = true, carriedPositionMs = resume, cinemaApproved = true)
            if (downgrade != null && currentStreamUrl == candidate.getStreamUrl()) {
                android.widget.Toast.makeText(context, context.getString(R.string.cinema_resolution_downgrade,
                    downgrade.second, downgrade.first), android.widget.Toast.LENGTH_LONG).show()
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed check must not escape to a legacy source switch.
        } finally {
            if (currentCoroutineContext().isActive && playbackProfileCurrent() && !isInBackground &&
                currentStreamUrl == url && currentSourceRequestKey() == requestKey) {
                sourceFailoverJob = null
                cancelCinemaRuntimeOffer()
                if (stillWaiting()) {
                    stopSourceStreamSearch()
                    if (!offerManualAfterProviderNotice()) {
                        releasePlayer(flushPlaybackState = false)
                        surfaceSourceFailoverError(error, offerMpv)
                    }
                } else _uiState.update { it.copy(sourceFailoverNotice = null) }
            }
        }
    }
    sourceFailoverJob?.start()
    return true
}

private fun PlayerRuntimeController.markFailedSource(url: String) {
    if (url.isNotBlank()) deadSourceStreamUrls.add(url)
    serverPlayback.session(url)?.target?.let { deadSourceStreamUrls.add(it.key()) }
    _uiState.update { it.copy(deadSourceStreamUrls = deadSourceStreamUrls.toSet()) }
}

internal fun PlayerRuntimeController.finishSourceFailover() {
    cancelCinemaRuntimeOffer()
    sourceFailoverJob?.cancel()
    sourceFailoverJob = null
    sourceFailoverTimeoutJob?.cancel()
    sourceFailoverTimeoutJob = null
    sourceFailoverWindow = null
    if (_uiState.value.sourceFailoverNotice != null) _uiState.update { it.copy(sourceFailoverNotice = null) }
}

internal fun PlayerRuntimeController.cancelSourceSelectionForProfileChange() {
    if (hasCinemaRoute) {
        cinemaRuntimeOrigin.invalidate()
        cancelCinemaEpisodeLoad()
        finishSourceFailover()
        playbackRecoveryGate.cancel()
        playbackPreparationJob?.cancel()
        playbackPreparationJob = null
        releasePlayer(flushPlaybackState = false)
        _uiState.update { it.copy(error = context.getString(R.string.cinema_preset_stale), showLoadingOverlay = false) }
    }
    if (hasRestrictedFilmCut) {
        playbackRecoveryGate.cancel()
        playbackPreparationJob?.cancel()
        playbackPreparationJob = null
        releasePlayer(flushPlaybackState = false)
        _uiState.update { it.copy(error = context.getString(R.string.film_cut_source_unavailable), showLoadingOverlay = false) }
    }
    cancelNextEpisodePreload()
    nextEpisodeAutoPlayJob?.cancel()
    legacyNextAdvance = null
    legacyNextRequest = null
    episodeStreamsScope?.cancel()
    episodeStreamsCacheRequestKey = null
    if (sourceFailoverWindow != null || sourceSwitchStartPositionMs != null) {
        playbackRecoveryGate.cancel()
        playbackPreparationJob?.cancel()
        playbackPreparationJob = null
    }
    clearSourceStreams()
}

private fun PlayerRuntimeController.stopSourceStreamSearch() {
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    _uiState.update { it.copy(isLoadingSourceStreams = false) }
}

private fun PlayerRuntimeController.nextFailoverSource(window: SourceFailoverWindow): Stream? {
    val state = _uiState.value
    val streams = state.sourceAllStreams
    if (streams.isEmpty()) return null
    val serverTarget = serverPlayback.session(currentStreamUrl)?.target
    val currentIdx = findCurrentStreamIndex(
        streams = streams,
        currentStreamInfoHash = state.currentStreamInfoHash,
        currentStreamFileIdx = state.currentStreamFileIdx,
        currentStreamAddonName = state.currentStreamAddonName,
        currentStreamUrl = state.currentStreamUrl,
        currentStreamName = state.currentStreamName,
        currentStreamDescription = state.currentStreamDescription,
        currentFilename = currentFilename
    ).takeIf { it >= 0 } ?: indexOfServerTarget(streams, serverTarget)
    if (sourceStreamsCacheRequestKey == window.requestKey) {
        streams.getOrNull(currentIdx)?.let { playing ->
            SourceFailoverSelection.failoverKey(playing)?.let(window.attemptedKeys::add)
            SourceFailoverSelection.debridKey(playing)?.let(window.attemptedKeys::add)
        }
    }
    val request = currentSourceStreamsRequest()
    val settings = currentPlayerSettingsForReport
    val regexMatches = if (settings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH) {
        StreamAutoPlaySelector.filterByAutoPlayRegex(streams, settings.streamAutoPlayRegex).toSet()
    } else null
    val currentLabel = listOfNotNull(currentFilename, state.currentStreamName, state.currentStreamDescription).joinToString(" ")
    val wantsRemux = REMUX_SOURCE.containsMatchIn(currentLabel)
    val wantsDub = !languageChoice.usesSessionTracks && DUBBED_SOURCE.containsMatchIn(currentLabel)
    val knownTitle = contentName ?: title
    val currentCut = if (contentType.equals("movie", ignoreCase = true))
        FilmCutPolicy.evidence(null, null, null, null, null, currentFilename, knownTitle) else null
    val currentTimeline = currentCut?.cuts?.singleOrNull()?.let { cut ->
        FilmCutTimelineEvidence(contentId.orEmpty(), currentVideoId.orEmpty(), cut,
            currentInfoHash, currentFileIdx, currentVideoHash, currentVideoSize)
    }
    return SourceFailoverSelection.selectNext(
        streams = streams,
        currentIndex = currentIdx,
        listRequestKey = sourceStreamsCacheRequestKey,
        currentRequestKey = currentSourceRequestKey(),
        deadUrls = deadSourceStreamUrls,
        season = request?.season,
        episode = request?.episode,
        addonName = window.addonName,
        attemptedKeys = window.attemptedKeys,
        knownBytesPerSecond = { stream ->
            HostSpeeds.keyOf(stream.getStreamUrl())?.let { HostSpeeds.get(it)?.perDownloadBps }
        },
        matchesProfile = { stream ->
            val label = listOfNotNull(stream.behaviorHints?.filename, stream.name, stream.title, stream.description).joinToString(" ")
            val compatibleCut = currentCut == null || FilmCutFallbackPolicy.permits(currentCut, stream.filmCutEvidence(knownTitle)) {
                currentTimeline?.compatibleWith(
                    currentTimeline.copy(infoHash = stream.getEffectiveInfoHash(),
                        fileIdx = stream.getEffectiveFileIdx(), videoHash = stream.behaviorHints?.videoHash,
                        videoSize = stream.behaviorHints?.videoSize)
                ) == true
            }
            compatibleCut && matchesSessionLanguage(stream) &&
                (regexMatches == null || stream in regexMatches) &&
                (!wantsRemux || REMUX_SOURCE.containsMatchIn(label)) &&
                (!wantsDub || DUBBED_SOURCE.containsMatchIn(label))
        }
    )
}

private val REMUX_SOURCE = Regex("""\bremux\b""", RegexOption.IGNORE_CASE)
private val DUBBED_SOURCE = Regex("""\b(dublad[oa]s?|dubbed)\b""", RegexOption.IGNORE_CASE)

private fun PlayerRuntimeController.showSourceFailoverOverlay(notice: String) {
    _uiState.update {
        it.copy(
            error = null,
            showPauseOverlay = false,
            showLoadingOverlay = it.loadingOverlayEnabled,
            loadingMessage = notice,
            sourceFailoverNotice = notice
        )
    }
}

internal fun PlayerRuntimeController.surfaceSourceFailoverError(
    detailedError: String,
    offerMpvOnExhaustion: Boolean = false
) {
    cancelNextEpisodeAutoPlayOnFatalError()
    _uiState.update {
        it.copy(
            error = detailedError,
            showSwitchToMpvErrorAction = offerMpvOnExhaustion,
            sourceFailoverNotice = null,
            isPlaying = false,
            isBuffering = false,
            showLoadingOverlay = false,
            showPauseOverlay = false
        )
    }
}

/**
 * A startup-phase failure that has exhausted the fallback
 * ladders and both same-URL auto-retries advances to the next source instead
 * of surfacing the error screen. A URL that could not
 * produce a first frame through every recovery path is treated like a dead
 * source for this session.
 */
internal fun PlayerRuntimeController.attemptStartupExhaustedSourceFailover(detailedError: String): Boolean {
    if (hasRestrictedFilmCut) return false
    if (returnToDiscFeature(discPlaybackSession?.extraSession?.ticket, failed = true)) return true
    if (hasPresentedPlayback) return false
    Log.w(
        PlayerRuntimeController.TAG,
        "Startup recovery exhausted; attempting next-source failover for: ${detailedError.redactLinksForLog()}"
    )
    if (tryFreshLinkAfterStartupExhausted(detailedError)) return true
    return advanceToNextLiveSource(detailedError)
}

/**
 * Consumes one unit of the per-stream auto-recovery budget.
 *
 * Self-keys on the current stream URL: a genuine source switch resets the
 * counter without any external reset call. Returns false once the budget is
 * spent, at which point onPlayerError skips every fallback ladder and surfaces
 * the error to the user instead of silently re-preparing again.
 */
internal fun PlayerRuntimeController.consumeAutoRecoveryBudget(detailedError: String): Boolean {
    val url = currentStreamUrl
    if (url != autoRecoveryBudgetUrl) {
        autoRecoveryBudgetUrl = url
        autoRecoveryCountForCurrentStream = 0
    }
    autoRecoveryCountForCurrentStream += 1
    if (autoRecoveryCountForCurrentStream > MAX_TOTAL_AUTO_RECOVERIES_PER_STREAM) {
        Log.w(
            PlayerRuntimeController.TAG,
            "Auto-recovery budget exhausted ($MAX_TOTAL_AUTO_RECOVERIES_PER_STREAM recoveries) " +
                "for host=${url.safeHost()}; surfacing error instead of retrying: ${detailedError.redactLinksForLog()}"
        )
        return false
    }
    return true
}
