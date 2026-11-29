package com.nuvio.tv.updater

import com.nuvio.tv.updater.model.AppUpdate
import org.junit.Assert.*
import org.junit.Test

class UpdateTransferUiTest {
    private val release = AppUpdate("3.0.0", "DanPlus", "", null, "test.apk", "", 100L, 1649L)
    private val state = UpdateUiState(update = release, isUpdateAvailable = true)

    @Test fun backgroundProgressIsVisible() {
        val result = state.withTransfer(UpdateTransfer(release.dismissalKey, 64L, 100L, 20L))
        assertTrue(result.isDownloading)
        assertFalse(result.isManualDownloading)
        assertEquals(0.64f, result.downloadProgress!!, 0.001f)
        assertEquals(64L, result.downloadBytes)
    }

    @Test fun unknownLengthAndWrongReleaseDoNotInventProgress() {
        val unknown = state.withTransfer(UpdateTransfer(release.dismissalKey, 42L, null, null))
        assertTrue(unknown.isDownloading)
        assertNull(unknown.downloadProgress)
        assertFalse(state.withTransfer(UpdateTransfer("old", 99L, 100L, null)).isDownloading)
    }

    @Test fun transferEndsAndManualWaitRemainsDistinct() {
        val downloading = state.withTransfer(UpdateTransfer(release.dismissalKey, 100L, 100L, null))
        assertFalse(downloading.withTransfer(null).isDownloading)
        assertTrue(state.copy(isDownloading = true, isManualDownloading = true).withTransfer(null).isDownloading)
    }

    @Test fun installActiveAndTerminalPhases() {
        assertTrue(ManualInstallPhase.INSTALLING.isActive)
        assertTrue(ManualInstallPhase.CONFIRMATION.isActive)
        assertTrue(ManualInstallPhase.SYSTEM_INSTALLER.isActive)
        assertFalse(ManualInstallPhase.SUCCESS.isActive)
        assertFalse(ManualInstallPhase.FAILED.isActive)
        assertFalse(state.copy(manualInstallPhase = ManualInstallPhase.INSTALLING)
            .withTransfer(UpdateTransfer(release.dismissalKey, 42L, 100L, null)).isDownloading)
    }
}
