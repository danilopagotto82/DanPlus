package com.nuvio.tv.ui.screens.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackTransferRateSamplerTest {
    @Test fun malformedCounterOrTimeCannotSeedDeliveryWindow() {
        val rate = PlaybackTransferRateSampler()
        rate.sample(sample(0, 0))
        rate.sample(sample(1000, 1000))
        assertNull(rate.sample(sample(-1, 2000)).currentBps)
        assertNull(rate.sample(sample(2000, 3000)).currentBps)
        assertEquals(8000.0, rate.sample(sample(3000, 4000)).currentBps!!, 0.0)
        assertNull(rate.sample(sample(4000, -1)).currentBps)
        assertNull(rate.sample(sample(5000, 5000)).currentBps)
        assertEquals(8000.0, rate.sample(sample(6000, 6000)).currentBps!!, 0.0)
    }

    private fun sample(bytes: Long, ms: Long, id: Long = 1, coverage: PlaybackTransferCoverage = PlaybackTransferCoverage.PROGRESSIVE) =
        PlaybackTransferSnapshot(id, ms, coverage, bytes, bytes, null, null)

    @Test fun `passive delivery needs five real positive windows and resets on endpoint change`() {
        val rate = PlaybackTransferRateSampler()
        val endpoint = PlaybackEndpoint("https", "cdn.example", 443)
        fun snap(n: Int) = sample(n * 200000L, n * 1000L).copy(endpoint = endpoint)
        rate.sample(snap(0))
        for (i in 1..4) assertNull(rate.sample(snap(i)).observedDeliveryBps)
        val ready = rate.sample(snap(5))
        assertEquals(1600000.0, ready.observedDeliveryBps!!, 0.0)
        assertEquals(5, ready.observedWindows)
        assertNull(rate.sample(snap(6).copy(endpoint = endpoint.copy(host = "other.example"))).observedDeliveryBps)
    }

    @Test fun `idle cache and partial windows do not teach delivery`() {
        val rate = PlaybackTransferRateSampler()
        val endpoint = PlaybackEndpoint("https", "cdn.example", 443)
        for (i in 0..10) {
            val snap = sample(0, i * 1000L).copy(endpoint = endpoint, readBytes = i * 200000L)
            assertNull(rate.sample(snap).observedDeliveryBps)
        }
        for (i in 0..10) assertNull(rate.sample(sample(i * 200000L, i * 1000L,
            coverage = PlaybackTransferCoverage.CHUNKED_PARTIAL).copy(endpoint = endpoint)).observedDeliveryBps)
    }

    @Test fun `first sample is unavailable then wall-time delivery is measured`() {
        val rate = PlaybackTransferRateSampler()
        assertNull(rate.sample(sample(800, 0)).currentBps)
        assertEquals(8000.0, rate.sample(sample(1800, 1000)).currentBps!!, 0.0)
    }
    @Test fun `zero means no counted bytes and does not retain an old positive rate`() {
        val rate = PlaybackTransferRateSampler()
        rate.sample(sample(0, 0)); rate.sample(sample(1000, 1000))
        assertEquals(0.0, rate.sample(sample(1000, 2000)).currentBps!!, 0.0)
    }
    @Test fun `short refill across windows retains sampled average peak bytes and age origin`() {
        val rate = PlaybackTransferRateSampler()
        rate.sample(sample(0, 0))
        rate.sample(sample(1000, 1000)); rate.sample(sample(4000, 2000))
        val burst = rate.sample(sample(4000, 3000)).lastBurst!!
        assertEquals(4000L, burst.bytes)
        assertEquals(16000.0, burst.averageBps, 0.0)
        assertEquals(24000.0, burst.peakBps, 0.0)
        assertEquals(2000L, burst.endedAtMs)
        assertEquals(burst, rate.sample(sample(4000, 4000)).lastBurst)
    }
    @Test fun `variable sample duration uses elapsed time without loader or pause gating`() {
        val rate = PlaybackTransferRateSampler(); rate.sample(sample(0, 0))
        assertEquals(8000.0, rate.sample(sample(250, 250)).currentBps!!, 0.0)
        assertEquals(8000.0, rate.sample(sample(2500, 2500)).currentBps!!, 0.0)
    }
    @Test fun `tiny window accumulates until meaningful interval`() {
        val rate = PlaybackTransferRateSampler(); rate.sample(sample(0, 0))
        assertNull(rate.sample(sample(500, 10)).currentBps)
        assertEquals(8000.0, rate.sample(sample(1000, 1000)).currentBps!!, 0.0)
    }
    @Test fun `session replacement counter reset and long gap cannot spike or reuse last burst`() {
        for (next in listOf(sample(900000, 3000, id = 2), sample(0, 3000), sample(900000, 10000), sample(100, 1))) {
            val rate = PlaybackTransferRateSampler()
            rate.sample(sample(0, 0)); rate.sample(sample(100, 1000)); rate.sample(sample(100, 2000))
            val result = rate.sample(next)
            assertNull(result.currentBps); assertNull(result.lastBurst)
        }
    }
    @Test fun `unsupported route is unavailable and partial route retains explicit scope`() {
        val rate = PlaybackTransferRateSampler()
        assertNull(rate.sample(sample(0, 0, coverage = PlaybackTransferCoverage.UNAVAILABLE)).currentBps)
        assertNull(rate.sample(sample(100, 1000, coverage = PlaybackTransferCoverage.UNAVAILABLE)).currentBps)
        rate.sample(sample(0, 2000, coverage = PlaybackTransferCoverage.CHUNKED_PARTIAL))
        val result = rate.sample(sample(1000, 3000, coverage = PlaybackTransferCoverage.CHUNKED_PARTIAL))
        assertEquals(PlaybackTransferCoverage.CHUNKED_PARTIAL, result.sample.coverage)
        assertEquals(8000.0, result.currentBps!!, 0.0)
    }
    @Test fun `large byte delta uses floating conversion without long multiplication overflow`() {
        val rate = PlaybackTransferRateSampler(); rate.sample(sample(0, 0))
        val bps = rate.sample(sample(Long.MAX_VALUE, 1000)).currentBps!!
        assertTrue(bps > 0); assertTrue(bps.isFinite())
    }
    @Test fun strictAdvisoryUsesRealRecentWindowsAndKnownDuration() {
        val sampler=PlaybackTransferRateSampler()
        val ep=PlaybackEndpoint("https","cdn.example",443)
        fun snap(bytes:Long,ms:Long,revision:Long=1)=sample(bytes,ms).copy(endpoint=ep,
            endpointRevision=revision,contentLength=1_000_000L)
        sampler.sample(snap(0,0))
        for (i in 1..5) assertNull(sampler.sample(snap(i*200000L,i*1000L)).advisoryDeliveryBps)
        for (i in 1..2) assertNull(sampler.sample(snap(1000000L+i*1048576L,5000L+i*1000L)).advisoryDeliveryBps)
        val bytes=1000000L+3*1048576L
        val ready=sampler.sample(snap(bytes,8000))
        assertEquals(8388608.0,ready.advisoryDeliveryBps!!,0.0)
        assertEquals(3,ready.advisoryWindows)
        assertNull(ready.advisoryHeadroom(null))
        assertNull(ready.advisoryHeadroom(0L))
        assertTrue(ready.advisoryHeadroom(1000L)!! < 1.0)
        var expired=ready
        for (ms in 9000L..70000L step 1000L) expired=sampler.sample(snap(bytes,ms))
        assertNull(expired.advisoryDeliveryBps)
        assertNull(expired.observedDeliveryBps)
        assertEquals(0,expired.advisoryWindows)
        for (i in 1..3) sampler.sample(snap(bytes+i*1048576L,70000L+i*1000L))
        assertNull(sampler.sample(snap(bytes+4*1048576L,74000L,2)).advisoryDeliveryBps)
    }
    @Test fun unverifiedEndpointCannotTeachDelivery() {
        val sampler=PlaybackTransferRateSampler()
        val ep=PlaybackEndpoint("https","cdn.example",443)
        for (i in 0..6) {
            val rate=sampler.sample(sample(i*1048576L,i*1000L).copy(endpoint=ep,endpointVerified=false))
            assertNull(rate.advisoryDeliveryBps);assertNull(rate.observedDeliveryBps)
        }
    }
    @Test fun persistedObservationUsesRealWindowRangeNotIdleTick() {
        val sampler=PlaybackTransferRateSampler()
        val ep=PlaybackEndpoint("https","cdn.example",443)
        val tracker=com.nuvio.tv.core.network.DiagnosticNetworkTracker()
        tracker.start();tracker.available("a");tracker.capabilities("a","wifi");tracker.links("a","route")
        val token=tracker.token("a")
        val scope=requireNotNull(tracker.deliveryScope(token,token,1,2,ep))
        sampler.sample(sample(0,0).copy(endpoint=ep))
        for (i in 1..3) sampler.sample(sample(i*1048576L,i*1000L).copy(endpoint=ep))
        val idle=sampler.sample(sample(3*1048576L,4000L).copy(endpoint=ep))
        val obs=requireNotNull(com.nuvio.tv.core.player.CinemaDeliveryObservation.fromRate(scope,idle))
        assertEquals(1000L,obs.oldestMs)
        assertEquals(3000L,obs.newestMs)
        assertTrue(obs.validAt(61000L))
        assertFalse(obs.validAt(61001L))
        assertFalse(obs.validAt(2999L))
        assertNull(com.nuvio.tv.core.player.CinemaDeliveryObservation.fromRate(scope,idle.copy(sample=idle.sample.copy(endpointVerified=false))))
        assertNull(com.nuvio.tv.core.player.CinemaDeliveryObservation.fromRate(scope,idle.copy(sample=idle.sample.copy(endpoint=ep.copy(host="other.example")))))
    }
    @Test fun passiveCaptureCannotBridgeRouteConsentOrPlaybackGaps() {
        val ep=PlaybackEndpoint("https","cdn.example",443)
        val tracker=com.nuvio.tv.core.network.DiagnosticNetworkTracker()
        tracker.start();tracker.available("a");tracker.capabilities("a","wifi");tracker.links("a","route")
        val token=tracker.token("a")
        val first=requireNotNull(tracker.deliveryScope(token,token,1,7,ep))
        val capture=CinemaDeliveryCapture()
        fun snap(i:Int, id:Long=1L)=sample(i*1048576L,i*1100L,id).copy(endpoint=ep)
        for (i in 0..2) assertNull(capture.observe(first,snap(i),true))
        assertNotNull(capture.observe(first,snap(3),true))
        assertNull(capture.observe(first,snap(4).copy(networkBytes=3*1048576L),true))
        assertNull(capture.observe(first,snap(5),false))
        for (i in 6..8) assertNull(capture.observe(first,snap(i),true))
        assertNotNull(capture.observe(first,snap(9),true))
        tracker.links("a","new-route")
        val fresh=tracker.token("a")
        val second=requireNotNull(tracker.deliveryScope(fresh,fresh,1,7,ep))
        for (i in 10..12) assertNull(capture.observe(second,snap(i),true))
        assertNotNull(capture.observe(second,snap(13),true))
        assertNull(capture.observe(second,null,true))
        for (i in 14..16) assertNull(capture.observe(second,snap(i,2),true))
        assertNotNull(capture.observe(second,snap(17,2),true))
        assertNull(capture.observe(second,snap(18,2).copy(endpointVerified=false),true))
        assertNull(capture.observe(second,snap(19,2),true))
    }
}
