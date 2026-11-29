package com.nuvio.tv.updater

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ManualInstallPhase {
    IDLE, INSTALLING, CONFIRMATION, SYSTEM_INSTALLER, SUCCESS, FAILED;
    val isActive: Boolean get() = this == INSTALLING || this == CONFIRMATION || this == SYSTEM_INSTALLER
}

/** Process-local status; the persisted downloaded version confirms success after replacement/relaunch. */
internal object ManualInstallFeedback {
    private val mutable = MutableStateFlow(ManualInstallPhase.IDLE)
    val phase = mutable.asStateFlow()
    fun set(phase: ManualInstallPhase) { mutable.value = phase }
}
