package com.nuvio.tv.core.assessment

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.nuvio.tv.domain.model.DebridStreamResolution as Res
import com.nuvio.tv.domain.model.DebridStreamQuality as Qual
import com.nuvio.tv.domain.model.DebridStreamEncode as Encode
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.VodCacheSizeMode
import com.nuvio.tv.ui.screens.player.NuvioExoPlayerPerformanceHelper
import java.security.MessageDigest

internal data class SignatureEnvironment(val network: String?, val hdmi: String?, val estimatedMbps: Int?, val validated: Boolean) {
    val key: String? get() = if (network != null && hdmi != null) "$network:$hdmi" else null
}
private fun signatureHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/** Read-only, no decoder enumeration, downloads, callbacks or polling. */
@Suppress("DEPRECATION")
internal fun signatureEnvironment(activity: Activity): SignatureEnvironment {
    val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val net = runCatching { cm?.activeNetwork }.getOrNull()
    val cap = runCatching { cm?.getNetworkCapabilities(net ?: return@runCatching null) }.getOrNull()
    val transport = when {
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "vpn"
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
        cap?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
        else -> null
    }
    val gateway = runCatching { cm?.getLinkProperties(net ?: return@runCatching null)?.routes
        ?.filter { it.isDefaultRoute }?.mapNotNull { it.gateway?.hostAddress }?.sorted()?.joinToString(",") }.getOrNull()
    val wifi = if (transport == "wifi") runCatching {
        val wm = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        wm?.connectionInfo?.ssid?.takeUnless { it.isBlank() || it == "<unknown ssid>" }
    }.getOrNull() else null
    val network = transport?.takeIf { !gateway.isNullOrBlank() || wifi != null }?.let {
        signatureHash("$it|$gateway|$wifi")
    }
    val audio = AssessmentAudioInstallation.routeFingerprint(activity)
    val display = runCatching { activity.windowManager.defaultDisplay.supportedModes
        .map { "${it.physicalWidth}x${it.physicalHeight}" }.distinct().sorted().joinToString(",") }.getOrNull()
    val hdmi = if (audio != null && !display.isNullOrBlank()) signatureHash("$audio|$display") else null
    return SignatureEnvironment(network, hdmi, cap?.linkDownstreamBandwidthKbps?.takeIf { it > 0 }?.div(1000),
        cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
}
internal data class SignatureQuickPlan(val quality: SignatureQuality, val settings: AssessmentApplyPlan,
    val sources: AssessmentSourcePlan, val buffer: IntentProfileOption?, val safeLimitMb: Int)
internal fun signatureSourcePlan(base: DebridStreamPreferences, capabilities: AssessmentSourceCapabilities,
    quality: SignatureQuality): AssessmentSourcePlan? {
    val allowed = Res.defaultOrder.filter { it.value in 1..quality.ceiling && it !in base.excludedResolutions }
    if (allowed.isEmpty()) return null
    val evaluated = assessSourcePreferences(base, capabilities,
        if (quality.ceiling == 2160) AssessmentSourceHeadroom.ENOUGH else AssessmentSourceHeadroom.LIMITED)
    val preferredQuality = if (quality.remux) Qual.BLURAY_REMUX else Qual.WEB_DL
    val exclusions = when {
        quality.remux -> base.excludedQualities - Qual.BLURAY_REMUX
        quality.ceiling >= 2160 -> base.excludedQualities
        else -> (base.excludedQualities + Qual.BLURAY_REMUX).distinct()
    }
    if (base.requiredQualities.isNotEmpty() && base.requiredQualities.all { it in exclusions }) return null
    val prefs = evaluated.recommended.copy(
        preferredResolutions = allowed + base.preferredResolutions.filterNot { it in allowed },
        requiredResolutions = allowed,
        preferredQualities = listOf(preferredQuality) + base.preferredQualities.filterNot { it == preferredQuality },
        excludedQualities = exclusions,
        preferConfirmedCache = true
    )
    return AssessmentSourcePlan(base, prefs, evaluated.evaluatedFields +
        setOf(AssessmentSourceField.RESOLUTION, AssessmentSourceField.RESOLUTION_LIMIT, AssessmentSourceField.QUALITY,
            AssessmentSourceField.CACHE), allowed.first())
}
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun signatureQuickPlan(activity: Activity, current: PlayerSettings, base: DebridStreamPreferences,
    environment: SignatureEnvironment, requested: SignatureQuality? = null): SignatureQuickPlan? {
    val facts = AssessmentDeviceFacts.capture(activity, activity, current, includeSourceCapabilities = true)
    val caps = facts.sourceCapabilities ?: return null
    val ram = NuvioExoPlayerPerformanceHelper.getDevicePhysicalRamBytes(activity)
    val fullHd = caps.displayResolution != null && caps.fullHdCodecs.any { it.value == true }
    val fourK = caps.displayResolution == Res.P2160 && caps.ultraHdCodecs.any { it.value == true }
    val shield = Build.MANUFACTURER.equals("NVIDIA", true) && Build.MODEL.contains("SHIELD", true)
    val available = signatureQuality(SignatureCapabilities(fullHd, fourK, caps.ultraHdCodecs[Encode.HEVC] == true,
        ram, environment.validated, environment.estimatedMbps, shield))
    val quality = requested ?: available
    val sources = signatureSourcePlan(base, caps, quality) ?: return null
    val autoMb = minOf(facts.safeLimitMb, NuvioExoPlayerPerformanceHelper.getAutoBufferMb(activity))
    val seconds = AssessmentBufferRules.capacitySecondsBinary(AssessmentBufferRules.usableBufferBytes(autoMb),
        quality.bitrateEstimateMbps)
    val maxMs = seconds?.takeIf { it >= 10 }?.let { AssessmentBufferRules.recommendedMaxBufferSeconds(it) * 1000 }
    val buffer = maxMs?.let { IntentProfileOption(ProfileKind.BALANCED, "", "",
        minOf(3000, it), minOf(5000, it), minOf(20000, it)) }
    val audio = caps.hdmiAudio
    val pcm = facts.audioRoute?.let { route ->
        route.isBluetooth || (route.key.startsWith("type:hdmi") && audio != null &&
            !audio.ac3 && !audio.eac3 && !audio.trueHd && !audio.dts && !audio.dtsHd)
    } == true
    val plan = AssessmentApplyPlan(
        bufferEngineEnabled = AssessmentBufferRules.bufferEngineChange(current.bufferEngineEnabled),
        bufferBudgetManaged = AssessmentBufferRules.managedBudgetChange(current.bufferBudgetManaged),
        allowLargeTargetBuffer = AssessmentBufferRules.allowLargeChange(ram, current.allowLargeTargetBuffer),
        maxBufferMs = maxMs,
        vodCacheEnabled = true.takeIf { facts.autoCacheBytes > 0 && !current.vodCacheEnabled },
        vodCacheSizeMode = VodCacheSizeMode.AUTO.takeIf { facts.autoCacheBytes > 0 && current.vodCacheSizeMode != it },
        audioPreset = if (pcm) AssessmentAudioPreset.PCM_STEREO.takeIf { it != AssessmentAudioPreset.capture(current) } else null
    )
    return SignatureQuickPlan(quality, plan, sources, buffer, facts.safeLimitMb)
}
