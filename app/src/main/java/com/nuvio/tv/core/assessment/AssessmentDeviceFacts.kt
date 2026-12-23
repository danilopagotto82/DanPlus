package com.nuvio.tv.core.assessment

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.nuvio.tv.domain.model.DebridStreamEncode
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport
import com.nuvio.tv.ui.screens.player.isSoftwareDecoder
import android.app.Activity
import android.content.Context
import android.media.AudioManager
import com.nuvio.tv.ui.screens.player.AudioChainProbe
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.player.DisplayCapabilities
import com.nuvio.tv.core.player.DolbyVisionBaseLayerPolicy
import com.nuvio.tv.core.player.DoviBridge
import com.nuvio.tv.core.player.VodCacheSizing
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.VodCacheSizeMode
import com.nuvio.tv.ui.screens.player.AudioOutputRoute
import com.nuvio.tv.ui.screens.player.AudioOutputRouteDetector
import com.nuvio.tv.ui.screens.player.NuvioExoPlayerPerformanceHelper
import com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory
import kotlin.math.roundToInt

/** Queryable facts behind this assessment; capabilities remain platform claims. */
class AssessmentDeviceFacts internal constructor(
    val safeLimitMb: Int, val warningLimitMb: Int,
    internal val display: DisplayCapabilities.Snapshot,
    internal val policy: DolbyVisionBaseLayerPolicy.Result,
    internal val audioRoute: AudioOutputRoute?,
    internal val nativeFelUsable: Boolean, internal val autoCacheBytes: Long,
    internal val sourceCapabilities: AssessmentSourceCapabilities? = null
) {
    // Compare mode values, not framework object identity or list ordering.
    private val modes = display.supportedModes.map {
        listOf(it.modeId, it.physicalWidth, it.physicalHeight, (it.refreshRate * 1000f).roundToInt())
    }.toSet()
    fun sameAs(other: AssessmentDeviceFacts): Boolean =
        safeLimitMb == other.safeLimitMb && warningLimitMb == other.warningLimitMb &&
        display.apiSupported == other.display.apiSupported && display.currentModeId == other.display.currentModeId &&
        display.supportsFrameRateSwitching == other.display.supportsFrameRateSwitching &&
        display.supportsResolutionSwitching == other.display.supportsResolutionSwitching && modes == other.modes &&
        policy == other.policy && audioRoute == other.audioRoute && nativeFelUsable == other.nativeFelUsable &&
        sourceCapabilities == other.sourceCapabilities &&
        // Existing cache recommendation only changes on useful-cache availability; raw free bytes fluctuate.
        (autoCacheBytes > 0) == (other.autoCacheBytes > 0)

    companion object {
        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun capture(
            context: Context, activity: Activity?, settings: PlayerSettings, includeSourceCapabilities: Boolean = false
        ): AssessmentDeviceFacts {
            val display = activity?.let { DisplayCapabilities.detect(it) } ?: DisplayCapabilities.Snapshot.Unknown
            val policy = DolbyVisionBaseLayerPolicy.resolve(context, DoviBridge.isLibraryLoaded)
            val audioRoute = AudioOutputRouteDetector.detect(context)
            return AssessmentDeviceFacts(
                NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context),
                NuvioExoPlayerPerformanceHelper.getWarningNativeMemoryLimitMb(context),
                display, policy, audioRoute,
                settings.dv7HandlingMode == com.nuvio.tv.data.local.Dv7HandlingMode.NATIVE_FEL &&
                    com.nuvio.tv.core.player.amlfel.AmlFelSupport.isDeviceUsable(),
                VodCacheSizing.resolveMaxBytes(
                    PlayerMediaSourceFactory.reclaimableVodCacheSpaceBytes(context),
                    VodCacheSizeMode.AUTO,
                    settings.vodCacheSizeMb
                ),
                sourceCapabilities = if (includeSourceCapabilities) readSourceCapabilities(context, display, policy, audioRoute) else null
            )
        }

        @androidx.annotation.OptIn(UnstableApi::class)
        private fun readSourceCapabilities(
            context: Context,
            display: DisplayCapabilities.Snapshot,
            policy: DolbyVisionBaseLayerPolicy.Result,
            route: AudioOutputRoute?
        ): AssessmentSourceCapabilities {
            val resolution = if (!display.apiSupported || display.supportedModes.none { it.modeId == display.currentModeId }) {
                null
            } else when {
                display.supportedModes.any { it.physicalWidth >= 3840 && it.physicalHeight >= 2160 } -> DebridStreamResolution.P2160
                display.supportedModes.any { it.physicalWidth >= 1920 && it.physicalHeight >= 1080 } -> DebridStreamResolution.P1080
                else -> null
            }
            val hasDv = policy.displayDv &&
                (policy.codecSupportsDvheDtb || policy.codecSupportsDvheStn || policy.codecSupportsDvheSt)
            val hdr = if (!policy.hdrCapsKnown) null else buildSet<DebridStreamVisualTag> {
                if (hasDv) addAll(listOf(DebridStreamVisualTag.DV, DebridStreamVisualTag.DV_ONLY))
                if (policy.displayHdr10) addAll(listOf(DebridStreamVisualTag.HDR10, DebridStreamVisualTag.HDR_ONLY, DebridStreamVisualTag.HDR))
                if (policy.displayHdr10Plus) add(DebridStreamVisualTag.HDR10_PLUS)
                if (policy.displayHlg) add(DebridStreamVisualTag.HLG)
                if (hasDv && policy.displayHdr10) add(DebridStreamVisualTag.HDR_DV)
                if (isEmpty()) add(DebridStreamVisualTag.SDR)
            }
            val mimeTypes = mapOf(
                DebridStreamEncode.HEVC to MimeTypes.VIDEO_H265,
                DebridStreamEncode.AVC to MimeTypes.VIDEO_H264,
                DebridStreamEncode.AV1 to MimeTypes.VIDEO_AV1
            )
            val decoders = mimeTypes.mapValues { (_, mime) ->
                runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false).filterNot(::isSoftwareDecoder) }.getOrNull()
            }
            fun supports(width: Int, height: Int) = decoders.mapValues { (_, entries) ->
                runCatching { entries?.any { it.isVideoSizeAndRateSupportedV21(width, height, 24.0) } }.getOrNull()
            }
            return AssessmentSourceCapabilities(
                resolution, hdr, supports(1920, 1080), supports(3840, 2160),
                if (route?.key?.startsWith("type:hdmi") == true) {
                    val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val deviceEncodings = runCatching {
                        manager?.let { AudioChainProbe.hdmiOutputDevices(it) }
                            ?.mapNotNull { it.encodings.toSet().takeIf { encodings -> encodings.isNotEmpty() } }
                            ?.reduceOrNull { left, right -> left intersect right }
                    }.getOrNull()
                    val plugEncodings = AudioChainProbe.hdmiPlugSnapshot(context).encodings
                    AssessmentHdmiAudioEvidence.confirmedDirectSupport(
                        AudioCapabilityReport.probeDirectSupport(), deviceEncodings, plugEncodings
                    )
                } else null
            )
        }
    }
}
