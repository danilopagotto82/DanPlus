package com.nuvio.tv.updater

internal fun UpdateUiState.withTransfer(transfer: UpdateTransfer?): UpdateUiState {
    if (isInstalling || manualInstallPhase == ManualInstallPhase.SUCCESS) return this
    if (transfer == null || transfer.release != update?.dismissalKey) {
        return if (isManualDownloading) this else copy(isDownloading = false, downloadProgress = null)
    }
    val total = transfer.total?.takeIf { it > 0 }
    return copy(
        isDownloading = true,
        downloadProgress = total?.let { (transfer.bytes.toDouble() / it).toFloat().coerceIn(0f, 1f) },
        downloadBytes = transfer.bytes,
        downloadTotal = total,
        downloadBytesPerSecond = transfer.bytesPerSecond
    )
}
