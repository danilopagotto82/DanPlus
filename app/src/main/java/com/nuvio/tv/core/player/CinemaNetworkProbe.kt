package com.nuvio.tv.core.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import com.nuvio.tv.core.network.BoundedNetworkSpeedTest
import com.nuvio.tv.core.network.DiagnosticPlaybackGuard
import com.nuvio.tv.core.network.DiagnosticRunCoordinator
import com.nuvio.tv.core.network.GeneralNetworkSpeedTest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A local, short-lived estimate. Never probes media links or runs during playback. */
internal object CinemaNetworkProbe {
    private data class Cached(val network: Network, val atMs: Long, val sample: CinemaAutoRecommendation.NetworkSample)
    @Volatile private var last: Cached? = null
    private val lock = Mutex()
    private val runner by lazy {
        BoundedNetworkSpeedTest(
            GeneralNetworkSpeedTest.createClient(), DiagnosticPlaybackGuard.shared,
            limits = BoundedNetworkSpeedTest.Limits(totalBytes = 8L * 1024 * 1024,
                totalMs = 4_000L, downloadMs = 2_000L, workers = 2),
            coordinator = DiagnosticRunCoordinator.shared
        )
    }

    private fun network(context: Context): Network? = runCatching {
        context.getSystemService(ConnectivityManager::class.java)?.let { manager ->
            manager.activeNetwork?.takeUnless { manager.isActiveNetworkMetered }
        }
    }.getOrNull()

    fun cached(context: Context): CinemaAutoRecommendation.NetworkSample? {
        val active = network(context) ?: return null
        val value = last ?: return null
        return value.sample.takeIf {
            value.network == active && SystemClock.elapsedRealtime() - value.atMs in 0L..300_000L
        }
    }

    suspend fun sample(context: Context): CinemaAutoRecommendation.NetworkSample? = lock.withLock {
        cached(context)?.let { return@withLock it }
        val active = network(context) ?: return@withLock null
        val result = try {
            runner.run()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock null
        }
        if (network(context) != active) return@withLock null
        val sample = CinemaAutoRecommendation.NetworkSample(
            result.mbps, result.latencyMs, result.failedWorkers, result.failure == null
        )
        // Cache an unsuccessful measurement briefly as well, to avoid repeated tests per title.
        last = Cached(active, SystemClock.elapsedRealtime(), sample)
        sample
    }
}