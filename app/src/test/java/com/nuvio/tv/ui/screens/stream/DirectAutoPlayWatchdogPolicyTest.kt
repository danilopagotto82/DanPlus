package com.nuvio.tv.ui.screens.stream

import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectAutoPlayWatchdogPolicyTest {
    @Test fun cancelledOwnerCannotPassAlreadyForegroundGate() = runTest {
        val foreground = MutableStateFlow(true)
        var returned = false
        var cancelled = false
        launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            try {
                DirectAutoPlayWatchdogPolicy.awaitForeground(foreground)
                returned = true
            } catch (_: CancellationException) {
                cancelled = true
            }
        }.join()
        assertFalse(returned)
        assertTrue(cancelled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `watchdog waits until host returns to foreground`() = runTest {
        val foreground = MutableStateFlow(false)
        val waiter = async {
            DirectAutoPlayWatchdogPolicy.awaitForeground(foreground)
        }

        runCurrent()
        assertFalse(waiter.isCompleted)

        foreground.value = true
        runCurrent()

        assertTrue(waiter.isCompleted)
    }

    @Test
    fun `resolved visible overlay is torn down only in foreground`() {
        assertTrue(
            DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                resolvedAutoPlayTarget = true,
                hostInForeground = true,
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = false
            )
        )
        assertFalse(
            DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                resolvedAutoPlayTarget = true,
                hostInForeground = false,
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = false
            )
        )
    }
}
