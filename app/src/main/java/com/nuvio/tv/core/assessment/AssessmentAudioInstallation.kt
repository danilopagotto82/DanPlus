package com.nuvio.tv.core.assessment

import android.content.Context
import android.media.AudioManager
import com.nuvio.tv.ui.screens.player.AudioCapabilityReport.DirectSupport
import com.nuvio.tv.ui.screens.player.AudioChainProbe
import com.nuvio.tv.ui.screens.player.AudioOutputRouteDetector
import org.json.JSONObject
import java.security.MessageDigest

enum class AssessmentAudioConnection { UNKNOWN, DIRECT_HDMI, ARC, EARC, OPTICAL }
enum class AssessmentSupportAnswer { UNKNOWN, YES, NO }
enum class AssessmentEvidenceProvenance { VERIFIED_PLAYBACK, DETECTED_DEVICE, USER_CONFIRMED, ESTIMATED, UNKNOWN }

/** Distinguishes verified HDMI/eARC audio transports from confirmed native Atmos object rendering (CI-AURA-01/05). */
data class AudioTransportEvidence(
    val eac3Supported: Boolean,
    val trueHdSupported: Boolean,
    val dtsSupported: Boolean,
    val dtsHdSupported: Boolean,
    val nativeAtmosConfirmed: Boolean,
    val provenance: AssessmentEvidenceProvenance,
    val verifiedPlaybackEac3: Boolean = false,
    val verifiedPlaybackTrueHd: Boolean = false,
    val verifiedPlaybackDts: Boolean = false,
    val verifiedPlaybackDtsHd: Boolean = false,
    val atmosProvenance: AssessmentEvidenceProvenance = AssessmentEvidenceProvenance.UNKNOWN
)

/** Device-local answers never create positive hardware evidence by themselves. */
data class AssessmentAudioInstallation(
    val routeFingerprint: String? = null,
    val topology: AssessmentAudioTopology = AssessmentAudioTopology.UNKNOWN,
    val connection: AssessmentAudioConnection = AssessmentAudioConnection.UNKNOWN,
    val atmosDdPlus: AssessmentSupportAnswer = AssessmentSupportAnswer.UNKNOWN,
    val atmosTrueHd: AssessmentSupportAnswer = AssessmentSupportAnswer.UNKNOWN,
    val dts: AssessmentSupportAnswer = AssessmentSupportAnswer.UNKNOWN,
    val dtsHd: AssessmentSupportAnswer = AssessmentSupportAnswer.UNKNOWN,
    val model: String = ""
) {
    val external: Boolean get() = topology == AssessmentAudioTopology.SOUNDBAR || topology == AssessmentAudioTopology.RECEIVER

    fun forRoute(route: String?): AssessmentAudioInstallation =
        if (route != null && route == routeFingerprint) this else AssessmentAudioInstallation(routeFingerprint = route)

    fun withTopology(value: AssessmentAudioTopology): AssessmentAudioInstallation =
        if (value == topology) this else AssessmentAudioInstallation(routeFingerprint = routeFingerprint, topology = value)

    internal fun restrictDirectSupport(support: DirectSupport?): DirectSupport? {
        if (support == null || topology == AssessmentAudioTopology.UNKNOWN) return null
        if (!external) return support.copy(trueHd = false, dtsHd = false)
        val lossless = connection == AssessmentAudioConnection.DIRECT_HDMI || connection == AssessmentAudioConnection.EARC
        return support.copy(
            eac3 = support.eac3 && connection != AssessmentAudioConnection.OPTICAL,
            trueHd = support.trueHd && lossless,
            dts = support.dts && dts != AssessmentSupportAnswer.NO,
            dtsHd = support.dtsHd && lossless && dtsHd != AssessmentSupportAnswer.NO
        )
    }

    internal fun mayPromoteGenericAtmos(support: DirectSupport?): Boolean =
        external && atmosDdPlus == AssessmentSupportAnswer.YES &&
            atmosTrueHd == AssessmentSupportAnswer.YES &&
            restrictDirectSupport(support)?.let { it.eac3 && it.trueHd } == true

    /** Separates confirmed transport codecs, user-confirmed Atmos and verified clip playback; never infers from brand/model. */
    internal fun audioTransportEvidence(
        support: DirectSupport?,
        verifiedPlayback: DirectSupport? = null
    ): AudioTransportEvidence {
        val restricted = restrictDirectSupport(support) ?: return AudioTransportEvidence(
            eac3Supported = false,
            trueHdSupported = false,
            dtsSupported = false,
            dtsHdSupported = false,
            nativeAtmosConfirmed = false,
            provenance = AssessmentEvidenceProvenance.UNKNOWN
        )
        val verifiedEac3 = restricted.eac3 && verifiedPlayback?.eac3 == true
        val verifiedTrueHd = restricted.trueHd && verifiedPlayback?.trueHd == true
        val verifiedDts = restricted.dts && verifiedPlayback?.dts == true
        val verifiedDtsHd = restricted.dtsHd && verifiedPlayback?.dtsHd == true
        val hasVerifiedPlayback = verifiedEac3 || verifiedTrueHd || verifiedDts || verifiedDtsHd
        val nativeAtmos = mayPromoteGenericAtmos(support)
        val atmosProvenance = if (nativeAtmos) AssessmentEvidenceProvenance.USER_CONFIRMED
            else AssessmentEvidenceProvenance.UNKNOWN
        val provenance = when {
            hasVerifiedPlayback -> AssessmentEvidenceProvenance.VERIFIED_PLAYBACK
            nativeAtmos -> AssessmentEvidenceProvenance.USER_CONFIRMED
            restricted.eac3 || restricted.trueHd || restricted.dts || restricted.dtsHd ->
                AssessmentEvidenceProvenance.DETECTED_DEVICE
            else -> AssessmentEvidenceProvenance.UNKNOWN
        }
        return AudioTransportEvidence(
            eac3Supported = restricted.eac3,
            trueHdSupported = restricted.trueHd,
            dtsSupported = restricted.dts,
            dtsHdSupported = restricted.dtsHd,
            nativeAtmosConfirmed = nativeAtmos,
            provenance = provenance,
            verifiedPlaybackEac3 = verifiedEac3,
            verifiedPlaybackTrueHd = verifiedTrueHd,
            verifiedPlaybackDts = verifiedDts,
            verifiedPlaybackDtsHd = verifiedDtsHd,
            atmosProvenance = atmosProvenance
        )
    }

    internal fun encode(): String = JSONObject().apply {
        routeFingerprint?.let { put("route", it) }
        put("topology", topology.name); put("connection", connection.name)
        put("atmosDdPlus", atmosDdPlus.name); put("atmosTrueHd", atmosTrueHd.name)
        put("dts", dts.name); put("dtsHd", dtsHd.name); put("model", model.take(120))
    }.toString()

    companion object {
        internal fun decode(raw: String): AssessmentAudioInstallation? = runCatching {
            val j = JSONObject(raw)
            fun answer(key: String) = AssessmentSupportAnswer.entries.firstOrNull { it.name == j.optString(key) }
                ?: AssessmentSupportAnswer.UNKNOWN
            AssessmentAudioInstallation(
                routeFingerprint = j.optString("route").takeIf { it.isNotBlank() },
                topology = AssessmentAudioTopology.entries.firstOrNull { it.name == j.optString("topology") }
                    ?: AssessmentAudioTopology.UNKNOWN,
                connection = AssessmentAudioConnection.entries.firstOrNull { it.name == j.optString("connection") }
                    ?: AssessmentAudioConnection.UNKNOWN,
                atmosDdPlus = answer("atmosDdPlus"), atmosTrueHd = answer("atmosTrueHd"),
                dts = answer("dts"), dtsHd = answer("dtsHd"), model = j.optString("model").take(120)
            )
        }.getOrNull()

        internal fun routeFingerprint(context: Context): String? = runCatching {
            val route = AudioOutputRouteDetector.detect(context) ?: return null
            val parts = mutableListOf(route.key)
            if (route.key.startsWith("type:hdmi")) {
                val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                val hdmi = manager?.let { AudioChainProbe.hdmiOutputDevices(it) }.orEmpty()
                val plug = AudioChainProbe.hdmiPlugSnapshot(context)
                if (plug.unplugged) return null
                parts.addAll(hdmi.map { device ->
                    listOf(device.type.toString(), device.encodings.sorted().joinToString(","),
                        device.channelCounts.sorted().joinToString(",")).joinToString(":")
                }.sorted())
                parts.add(plug.encodings?.sorted()?.joinToString(",") ?: "unknown")
            }
            MessageDigest.getInstance("SHA-256").digest(parts.joinToString("|").toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }
}
