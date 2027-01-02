package com.nuvio.tv.core.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureMemoryReleaseTest {
    private val mb = 1024L * 1024L

    @Test
    fun `only boxes sold as 2 GB or less let pictures go before playback`() {
        assertTrue(PictureMemoryRelease.releasesBeforePlayback(1_900L * mb))
        assertTrue(PictureMemoryRelease.releasesBeforePlayback(0L))
        assertFalse(PictureMemoryRelease.releasesBeforePlayback(2_900L * mb))
        assertFalse(PictureMemoryRelease.releasesBeforePlayback(3_800L * mb))
    }

    @Test
    fun `post-playback cleanup runs on 32-bit or small boxes and skips 64-bit high-ram boxes`() {
        // 32-bit Fire TV (even with >2.3 GB reported) -> cleans up after playback
        assertTrue(PictureMemoryRelease.releasesAfterPlayback(2_900L * mb, is64Bit = false))
        // 64-bit 2 GB modest box -> cleans up after playback
        assertTrue(PictureMemoryRelease.releasesAfterPlayback(1_900L * mb, is64Bit = true))
        // 64-bit Shield Pro (3 GB+) -> keeps decoded Home artwork warm
        assertFalse(PictureMemoryRelease.releasesAfterPlayback(3_000L * mb, is64Bit = true))
    }
}
