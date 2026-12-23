package com.nuvio.tv.ui.screens.player

internal data class PlaybackTransferBurst(val bytes: Long, val durationMs: Long, val peakBps: Double, val endedAtMs: Long) {
    val averageBps: Double get() = bytes.toDouble() * 8000.0 / durationMs
}
internal data class PlaybackTransferRate(val currentBps: Double?, val lastBurst: PlaybackTransferBurst?, val sample: PlaybackTransferSnapshot,
    val observedDeliveryBps: Double? = null, val observedWindows: Int = 0,
    val advisoryDeliveryBps: Double? = null, val advisoryWindows: Int = 0,
    val advisoryOldestMs: Long? = null, val advisoryNewestMs: Long? = null) {
    /** Ratio to known average media demand with a conservative 1.5x margin, never a hard veto. */
    fun advisoryHeadroom(durationMs: Long?): Double? {
        val size = sample.contentLength?.takeIf { it > 0L } ?: return null
        val duration = durationMs?.takeIf { it > 0L } ?: return null
        val delivery = advisoryDeliveryBps?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val demand = size.toDouble() * 8000.0 / duration
        return (delivery / (demand * 1.5)).takeIf { it.isFinite() && it > 0.0 }
    }
}

/** HUD-window delivery bursts, not LoadControl cycles or independent link-capacity measurements. */
internal class PlaybackTransferRateSampler {
    private var previous: PlaybackTransferSnapshot? = null
    private var burstBytes = 0L
    private var burstMs = 0L
    private var burstPeak = 0.0
    private var burstEnd = 0L
    private var lastBurst: PlaybackTransferBurst? = null
    // Positive, sufficiently long progressive delivery windows only. Session-local, no URL persistence.
    private data class DeliveryWindow(val endedAtMs: Long, val bps: Double)
    private val delivery = ArrayDeque<DeliveryWindow>()
    private val advisory = ArrayDeque<DeliveryWindow>()
    // Conservative local-session validity. No persistence or network identity inferred.
    private val recentWindowMs = 60_000L
    private fun prune(now: Long) {
        for (windows in listOf(delivery,advisory)) {
            while (windows.isNotEmpty() && now - windows.first().endedAtMs !in 0..recentWindowMs)
                windows.removeFirst()
        }
    }
    private fun estimate(windows: ArrayDeque<DeliveryWindow>, minimum: Int): Double? =
        windows.map { it.bps }.sorted().takeIf { it.size >= minimum }?.let { it[(it.size - 1) / 4] }
    private fun result(bps: Double?, now: PlaybackTransferSnapshot) =
        PlaybackTransferRate(bps,lastBurst,now,estimate(delivery,5),delivery.size,estimate(advisory,3),advisory.size,
            advisory.firstOrNull()?.endedAtMs,advisory.lastOrNull()?.endedAtMs)

    fun sample(now: PlaybackTransferSnapshot): PlaybackTransferRate {
        val old = previous
        if (now.networkBytes < 0L || now.sampledAtMs < 0L) {
            previous = null
            resetBurst()
            lastBurst = null
            delivery.clear()
            advisory.clear()
            return PlaybackTransferRate(null, null, now)
        }
        if (!now.coverage.available || old == null || old.sessionId != now.sessionId || old.coverage != now.coverage || old.endpoint != now.endpoint || old.endpointRevision != now.endpointRevision ||
            old.endpointVerified != now.endpointVerified ||
            now.networkBytes < old.networkBytes || now.sampledAtMs <= old.sampledAtMs ||
            now.sampledAtMs - old.sampledAtMs > 5000L) {
            previous = now
            resetBurst()
            lastBurst = null
            delivery.clear()
            advisory.clear()
            return PlaybackTransferRate(null, null, now)
        }
        val elapsed = now.sampledAtMs - old.sampledAtMs
        // Two consumers or closely spaced UI ticks must not turn a tiny interval into a spike.
        prune(now.sampledAtMs)
        if (elapsed < 250L) return result(null,now)
        previous = now
        val bytes = now.networkBytes - old.networkBytes
        val bps = bytes.toDouble() * 8000.0 / elapsed
        if (now.coverage == PlaybackTransferCoverage.PROGRESSIVE && now.endpoint != null && now.endpointVerified &&
            elapsed >= 750L && bytes >= 128 * 1024L && bps.isFinite()) {
            delivery.addLast(DeliveryWindow(now.sampledAtMs,bps))
            if (delivery.size > 20) delivery.removeFirst()
            if (elapsed >= 1000L && bytes >= 1024L * 1024L) {
                advisory.addLast(DeliveryWindow(now.sampledAtMs,bps))
                if (advisory.size > 20) advisory.removeFirst()
            }
        }
        if (bytes > 0) {
            burstBytes = if (Long.MAX_VALUE - burstBytes < bytes) Long.MAX_VALUE else burstBytes + bytes
            burstMs += elapsed
            burstPeak = maxOf(burstPeak, bps)
            burstEnd = now.sampledAtMs
        } else if (burstBytes > 0) {
            lastBurst = PlaybackTransferBurst(burstBytes, burstMs, burstPeak, burstEnd)
            resetBurst()
        }
        return result(bps,now)
    }

    private fun resetBurst() { burstBytes = 0; burstMs = 0; burstPeak = 0.0; burstEnd = 0 }
}

/** Independent passive sampler. Never bridge observations over owner, route or playback gaps. */
internal class CinemaDeliveryCapture {
    private var scope: com.nuvio.tv.core.player.CinemaDeliveryScope? = null
    private var sampler = PlaybackTransferRateSampler()
    private var emittedAt: Long? = null

    fun invalidate() {
        scope = null
        sampler = PlaybackTransferRateSampler()
        emittedAt = null
    }

    fun observe(current: com.nuvio.tv.core.player.CinemaDeliveryScope?, sample: PlaybackTransferSnapshot?,
        authorized: Boolean): com.nuvio.tv.core.player.CinemaDeliveryObservation? {
        if (!authorized || current == null || sample == null || !sample.endpointVerified ||
            sample.coverage != PlaybackTransferCoverage.PROGRESSIVE ||
            sample.endpoint?.let(current::matchesEndpoint) != true) {
            invalidate()
            return null
        }
        if (scope != current) {
            invalidate()
            scope = current
        }
        val rate = sampler.sample(sample)
        val observation = com.nuvio.tv.core.player.CinemaDeliveryObservation.fromRate(current,rate) ?: return null
        if (emittedAt?.let { observation.newestMs <= it } == true) return null
        emittedAt = observation.newestMs
        return observation
    }
}
