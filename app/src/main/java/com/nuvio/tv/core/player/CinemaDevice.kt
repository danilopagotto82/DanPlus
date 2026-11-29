package com.nuvio.tv.core.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.os.Build
import android.view.Display
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioCapabilities
import com.nuvio.tv.ui.screens.player.AudioOutputRouteDetector

internal data class CinemaDevice(
    val maxHeight: Int? = null,
    val hdrTypes: Set<Int> = emptySet(),
    val hardwareAv1: Boolean = false,
    val hardwareDv: Boolean = false,
    val directTrueHd: Boolean = false,
    val directDtsHd: Boolean = false,
    val metered: Boolean? = null,
    val audioRoute: String? = null,
    val model: String = ""
) {
    val resolutionCeiling: Int get() = maxHeight ?: 1080

    companion object {
        @androidx.annotation.OptIn(UnstableApi::class)
        fun capture(context: Context): CinemaDevice {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val codecs = if (Build.VERSION.SDK_INT >= 29) {
                runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
                    ?.filter { !it.isEncoder && it.isHardwareAccelerated }
                    ?.flatMap { it.supportedTypes.toList() }.orEmpty()
            } else emptyList()
            val connectivity = context.getSystemService(ConnectivityManager::class.java)
            val hdrTypes = if (Build.VERSION.SDK_INT >= 24) {
                display?.hdrCapabilities?.supportedHdrTypes?.toSet().orEmpty()
            } else emptySet()
            val audioRoute = runCatching { AudioOutputRouteDetector.detect(context) }.getOrNull()
            val audio = if (audioRoute?.isBluetooth == false) {
                runCatching { AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null) }.getOrNull()
            } else null
            return CinemaDevice(
                maxHeight = display?.supportedModes?.maxOfOrNull { it.physicalHeight }?.takeIf { it > 0 },
                hdrTypes = hdrTypes,
                hardwareAv1 = "video/av01" in codecs,
                hardwareDv = "video/dolby-vision" in codecs,
                directTrueHd = audio?.supportsEncoding(C.ENCODING_DOLBY_TRUEHD) == true,
                directDtsHd = audio?.supportsEncoding(C.ENCODING_DTS_HD) == true,
                metered = connectivity?.takeIf { it.activeNetwork != null }?.isActiveNetworkMetered,
                audioRoute = audioRoute?.label,
                model = listOf(Build.MANUFACTURER, Build.MODEL).distinct().joinToString(" ")
            )
        }
    }
}
