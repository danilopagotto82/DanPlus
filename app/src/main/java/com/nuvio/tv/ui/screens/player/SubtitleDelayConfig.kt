package com.nuvio.tv.ui.screens.player

internal const val SUBTITLE_DELAY_MIN_MS = -180_000
internal const val SUBTITLE_DELAY_MAX_MS = 180_000
internal const val SUBTITLE_DELAY_STEP_MS = 100
internal const val SUBTITLE_DELAY_FINE_STEP_MS = 25
internal const val SUBTITLE_DELAY_OVERLAY_TIMEOUT_MS = 20_000L

internal fun clampSubtitleDelayMs(valueMs: Int): Int =
    valueMs.coerceIn(SUBTITLE_DELAY_MIN_MS, SUBTITLE_DELAY_MAX_MS)

internal fun nudgeSubtitleDelayMs(currentMs: Int, deltaMs: Int): Int =
    clampSubtitleDelayMs(currentMs + deltaMs)
