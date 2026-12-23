package com.nuvio.tv.updater

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.updater.model.AppUpdate
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "UpdateInstall"

data class UpdateUiState(
    val isChecking: Boolean = false,
    val update: AppUpdate? = null,
    val isUpdateAvailable: Boolean = false,
    val isDownloading: Boolean = false,
    val isManualDownloading: Boolean = false,
    val manualInstallPhase: ManualInstallPhase = ManualInstallPhase.IDLE,
    val installedManually: Boolean = false,
    val downloadProgress: Float? = null,
    val downloadBytes: Long = 0,
    val downloadTotal: Long? = null,
    val downloadBytesPerSecond: Long? = null,
    val downloadedApkPath: String? = null,
    val showBanner: Boolean = false,
    val showUnknownSourcesDialog: Boolean = false,
    val errorMessage: String? = null,
    val feedbackMessage: String? = null,
    val updateBannerEnabled: Boolean = true,
    val autoInstallEnabled: Boolean = false,
    val autoInstallSupported: Boolean = BuildConfig.UPDATE_CHECK_ENABLED && !BuildConfig.DANPLUS_FAMILY_LOCAL && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    val autoInstallNoticeEnabled: Boolean = true,
    /** Release installed automatically since the last launch, shown in the banner until dismissed. */
    val installedUpdate: AppUpdate? = null
) {
    val isInstalling: Boolean get() = manualInstallPhase.isActive
}

@HiltViewModel
class UpdateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val updateRepository: UpdateRepository,
    private val updatePreferences: UpdatePreferences,
    private val downloadStore: UpdateDownloadStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(UpdateUiState())
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()
    private var updateCheckJob: Job? = null
    private var downloadJob: Job? = null

    fun cancelDownload() { downloadJob?.cancel() }

    init {
        viewModelScope.launch {
            combine(downloadStore.transfer, _uiState.map { it.update?.dismissalKey }.distinctUntilChanged()) { transfer, key ->
                transfer?.takeIf { it.release == key }
            }.collect { transfer ->
                _uiState.update { state -> state.withTransfer(transfer) }
            }
        }
        viewModelScope.launch {
            combine(updatePreferences.downloadedUpdate.distinctUntilChanged(), _uiState.map { it.update }.distinctUntilChanged()) { tracked, update ->
                tracked to update
            }.collectLatest { (tracked, update) ->
                if (update == null) return@collectLatest
                val file = if (tracked?.matchesRelease(update.tag, update.versionCode) == true)
                    withContext(Dispatchers.IO) { downloadStore.downloadedFileFor(update) } else null
                _uiState.update { state ->
                    if (state.update?.dismissalKey != update.dismissalKey || state.isManualDownloading || state.isInstalling) state
                    else if (file != null) state.copy(downloadedApkPath = file.absolutePath, isDownloading = false, downloadProgress = null)
                    else state.copy(downloadedApkPath = null).withTransfer(downloadStore.transfer.value)
                }
            }
        }
        viewModelScope.launch {
            ManualInstallFeedback.phase.collect { phase ->
                _uiState.update { state ->
                    state.copy(
                        manualInstallPhase = phase,
                        downloadedApkPath = if (phase == ManualInstallPhase.SUCCESS) null else state.downloadedApkPath,
                        isUpdateAvailable = phase != ManualInstallPhase.SUCCESS && state.isUpdateAvailable,
                        errorMessage = if (phase == ManualInstallPhase.FAILED) context.getString(R.string.ml10_install_failed) else state.errorMessage
                    )
                }
            }
        }
        viewModelScope.launch {
            val enabled = updatePreferences.updateBannerEnabled.first()
            try { updatePreferences.initializeForkStream() } catch (_: java.io.IOException) { /* Retry next launch. */ }
            val autoInstallEnabled = updatePreferences.autoInstallEnabled.first()
            val autoInstallNoticeEnabled = updatePreferences.autoInstallNoticeEnabled.first()
            _uiState.update {
                it.copy(
                    updateBannerEnabled = enabled,
                    autoInstallEnabled = autoInstallEnabled,
                    autoInstallNoticeEnabled = autoInstallNoticeEnabled
                )
            }
            val previousInstall = updatePreferences.downloadedUpdate.first()
            val automaticTag = updatePreferences.autoInstalledTag.first()
            if (previousInstall != null && previousInstall.versionCode == BuildConfig.VERSION_CODE.toLong() &&
                File(previousInstall.apkPath).name.startsWith("install-") && automaticTag != previousInstall.tag) {
                _uiState.update { it.copy(installedManually = true, showBanner = true, installedUpdate = AppUpdate(
                    tag = previousInstall.tag, title = previousInstall.tag, notes = "", releaseUrl = null,
                    assetName = "", assetUrl = "", assetSizeBytes = null, versionCode = previousInstall.versionCode)) }
            }
            val recovered = withContext(Dispatchers.IO) { downloadStore.clearIfInstalled() }
            if (recovered > 0) {
                val size = android.text.format.Formatter.formatShortFileSize(context, recovered)
                _uiState.update { it.copy(feedbackMessage = context.getString(R.string.ml06_space_recovered, size)) }
            }
            consumeAutoInstalledUpdate()
            syncBackgroundJobs()
            if (enabled && !BuildConfig.IS_DEBUG_BUILD) {
                checkForUpdates(force = false, showNoUpdateFeedback = false)
            }
        }
    }

    fun checkForUpdates(force: Boolean, showNoUpdateFeedback: Boolean) {
        if (!BuildConfig.UPDATE_CHECK_ENABLED) {
            _uiState.update {
                it.copy(
                    isChecking = false,
                    // A manual About-screen check gets the standard "no update" feedback.
                    feedbackMessage = if (showNoUpdateFeedback) {
                        context.getString(R.string.update_latest_version)
                    } else {
                        null
                    }
                )
            }
            return
        }
        if (_uiState.value.isDownloading || _uiState.value.isInstalling) return
        if (!force && !_uiState.value.updateBannerEnabled) return

        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isChecking = true,
                    showBanner = false,
                    showUnknownSourcesDialog = false,
                    errorMessage = null,
                    feedbackMessage = null
                )
            }

            val dismissedTag = updatePreferences.ignoredTag.first()
            val result = updateRepository.getLatestUpdate()
            try { updatePreferences.setLastCheckAtMs(System.currentTimeMillis()) } catch (_: java.io.IOException) { /* Check result remains usable. */ }

            result
                .onSuccess { update ->
                    val remoteNewer = VersionUtils.isRemoteNewer(update.tag, BuildConfig.VERSION_NAME, update.versionCode, BuildConfig.VERSION_CODE.toLong())
                    val downloadedFile = if (remoteNewer) downloadStore.downloadedFileFor(update) else null
                    // The release just installed carries the notes the "updated" banner can show.
                    val installedUpdate = _uiState.value.installedUpdate?.let { installed ->
                        if (installed.tag == update.tag) update else installed
                    }
                    if (remoteNewer && downloadedFile == null && update.dismissalKey != dismissedTag && !BuildConfig.IS_DEBUG_BUILD) {
                        UpdateJobService.scheduleCheckNow(context)
                    }
                    val shouldShow = UpdateBannerPolicy.shouldShow(
                        isRemoteNewer = remoteNewer,
                        force = force,
                        bannerEnabled = _uiState.value.updateBannerEnabled,
                        dismissedTag = dismissedTag,
                        updateTag = update.tag,
                        updateKey = update.dismissalKey
                    )

                    _uiState.update { state ->
                        state.copy(
                            isChecking = false,
                            update = update.takeIf { remoteNewer },
                            isUpdateAvailable = remoteNewer,
                            isDownloading = false,
                            downloadProgress = null,
                            downloadedApkPath = downloadedFile?.absolutePath,
                            showBanner = shouldShow || installedUpdate != null,
                            installedUpdate = installedUpdate,
                            showUnknownSourcesDialog = false,
                            errorMessage = null,
                            feedbackMessage = if (showNoUpdateFeedback && !remoteNewer) {
                                context.getString(R.string.update_latest_version)
                            } else {
                                null
                            }
                        ).withTransfer(downloadStore.transfer.value)
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            update = null,
                            isUpdateAvailable = false,
                            isDownloading = false,
                            downloadProgress = null,
                            downloadedApkPath = null,
                            showBanner = it.installedUpdate != null,
                            showUnknownSourcesDialog = false,
                            errorMessage = null,
                            feedbackMessage = if (showNoUpdateFeedback) {
                                if (error is NoEligibleUpdateException) {
                                    context.getString(R.string.update_latest_version)
                                } else {
                                    error.message ?: context.getString(R.string.update_error_check_failed)
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
        }
    }

    fun dismissBanner() {
        val state = _uiState.value
        if (state.isInstalling || state.isDownloading) return
        if (state.manualInstallPhase == ManualInstallPhase.SUCCESS) ManualInstallFeedback.set(ManualInstallPhase.IDLE)
        _uiState.update {
            it.copy(
                showBanner = false,
                showUnknownSourcesDialog = false,
                errorMessage = null,
                installedUpdate = null
            )
        }
        val tag = state.update?.dismissalKey
        if (tag != null) {
            viewModelScope.launch {
                updatePreferences.setIgnoredTag(tag)
            }
        }
    }

    fun dismissUnknownSourcesDialog() {
        _uiState.update { it.copy(showUnknownSourcesDialog = false) }
    }

    fun consumeFeedbackMessage() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }

    fun setUpdateBannerEnabled(enabled: Boolean) {
        val changed = _uiState.value.updateBannerEnabled != enabled
        _uiState.update {
            it.copy(
                updateBannerEnabled = enabled,
                showBanner = if (enabled) it.showBanner else false,
                showUnknownSourcesDialog = if (enabled) it.showUnknownSourcesDialog else false
            )
        }
        viewModelScope.launch {
            updatePreferences.setUpdateBannerEnabled(enabled)
            syncBackgroundJobs()
            if (enabled && changed && !BuildConfig.IS_DEBUG_BUILD) {
                checkForUpdates(force = false, showNoUpdateFeedback = false)
            }
        }
    }

    fun downloadUpdate() {
        if (!BuildConfig.UPDATE_CHECK_ENABLED) return
        if (_uiState.value.isDownloading || _uiState.value.isChecking || _uiState.value.isInstalling) return
        val update = _uiState.value.update ?: return
        _uiState.update { it.copy(isDownloading = true, isManualDownloading = true) }

        downloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = null,
                    downloadBytes = 0,
                    downloadTotal = null,
                    downloadBytesPerSecond = null,
                    errorMessage = null
                )
            }

            val result = try {
                withContext(Dispatchers.IO) { downloadStore.download(update) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                _uiState.update { it.copy(isDownloading = false, isManualDownloading = false, downloadProgress = null).withTransfer(downloadStore.transfer.value) }
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }

            result
                .onSuccess { file ->
                    _uiState.update {
                        it.copy(
                            isDownloading = false, isManualDownloading = false,
                            downloadProgress = null,
                            downloadedApkPath = file.absolutePath,
                            errorMessage = null
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            isDownloading = false, isManualDownloading = false,
                            downloadProgress = null,
                            downloadedApkPath = null,
                            errorMessage = error.message ?: context.getString(R.string.update_error_download_failed),
                            showBanner = true
                        )
                    }
                }
        }
    }

    fun discardDownload() {
        if (_uiState.value.isInstalling || _uiState.value.isDownloading) return
        val update = _uiState.value.update ?: return
        viewModelScope.launch {
            val reclaimed = withContext(Dispatchers.IO) { downloadStore.discardReady(update.tag, update.versionCode) }
            val ready = withContext(Dispatchers.IO) { downloadStore.downloadedFileFor(update) }
            _uiState.update { state ->
                if (state.update?.dismissalKey != update.dismissalKey) state
                else if (reclaimed != null) state.copy(
                    downloadedApkPath = ready?.absolutePath,
                    errorMessage = null,
                    feedbackMessage = context.getString(R.string.ml06_space_recovered,
                        android.text.format.Formatter.formatShortFileSize(context, reclaimed))
                ) else state.copy(
                    downloadedApkPath = ready?.absolutePath,
                    errorMessage = context.getString(R.string.ml06_discard_unavailable)
                )
            }
        }
    }

    fun installUpdateOrRequestPermission() {
        if (!BuildConfig.UPDATE_CHECK_ENABLED) return
        if (_uiState.value.isInstalling || _uiState.value.isDownloading || _uiState.value.isChecking || _uiState.value.manualInstallPhase == ManualInstallPhase.SUCCESS) return
        val update = _uiState.value.update ?: return
        if (_uiState.value.downloadedApkPath == null) return

        ManualInstallFeedback.set(ManualInstallPhase.INSTALLING)
        _uiState.update { it.copy(manualInstallPhase = ManualInstallPhase.INSTALLING, errorMessage = null, showBanner = true) }
        viewModelScope.launch {
            if (!ApkInstaller.canRequestPackageInstalls(context)) {
                ManualInstallFeedback.set(ManualInstallPhase.IDLE)
                _uiState.update { it.copy(showUnknownSourcesDialog = true, showBanner = true) }
                return@launch
            }
            _uiState.update { it.copy(showUnknownSourcesDialog = false) }
            try {
                val submitted = withContext(Dispatchers.IO) {
                    downloadStore.submitManualInstall(update) { file ->
                        _uiState.update { it.copy(downloadedApkPath = file.absolutePath) }
                        try {
                            ApkInstaller.install(context, file, background = false)
                        } catch (error: Exception) {
                            Log.w(TAG, "Session install failed, falling back to the system installer", error)
                            ApkInstaller.launchSystemInstaller(context, file)
                        }
                    }
                }
                if (!submitted) {
                    // An interrupted or lost download is recoverable: restart only the OTA download.
                    ManualInstallFeedback.set(ManualInstallPhase.IDLE)
                    _uiState.update { it.copy(manualInstallPhase = ManualInstallPhase.IDLE,
                        downloadedApkPath = null, errorMessage = null, showBanner = true) }
                    downloadUpdate()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                ManualInstallFeedback.set(ManualInstallPhase.IDLE)
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Manual OTA handoff failed", error)
                val recovered = withContext(Dispatchers.IO) { downloadStore.downloadedFileFor(update) }
                ManualInstallFeedback.set(ManualInstallPhase.FAILED)
                _uiState.update { it.copy(downloadedApkPath = recovered?.absolutePath,
                    errorMessage = context.getString(R.string.ml10_install_failed), showBanner = true) }
            }
        }
    }

    fun onInstallerReturned() {
        val phase = ManualInstallFeedback.phase.value
        if (phase == ManualInstallPhase.SYSTEM_INSTALLER) {
            // External installer has no reliable result callback; only actual installed version proves success.
            ManualInstallFeedback.set(ManualInstallPhase.IDLE)
        } else if (phase == ManualInstallPhase.CONFIRMATION) {
            viewModelScope.launch {
                val hasSession = withContext(Dispatchers.IO) {
                    runCatching { context.packageManager.packageInstaller.mySessions.isNotEmpty() }.getOrDefault(true)
                }
                if (ManualInstallFeedback.phase.value == phase) {
                    ManualInstallFeedback.set(if (hasSession) ManualInstallPhase.INSTALLING else ManualInstallPhase.IDLE)
                }
            }
        }
    }

    // Shows the "updated" banner once after the idle job installed a release, then forgets it.
    private suspend fun consumeAutoInstalledUpdate() {
        val tag = updatePreferences.autoInstalledTag.first() ?: return
        val code = updatePreferences.autoInstalledCode.first()
        val installedCode = BuildConfig.VERSION_CODE.toLong()
        // Still newer than the installed version means the install has not happened yet.
        if (VersionUtils.isRemoteNewer(tag, BuildConfig.VERSION_NAME, code, installedCode)) return
        updatePreferences.setAutoInstalledTag(null)
        if (VersionUtils.isRemoteNewer(BuildConfig.VERSION_NAME, tag, installedCode, code)) return
        if (!_uiState.value.autoInstallNoticeEnabled) return
        val installed = AppUpdate(
            tag = tag,
            title = tag,
            notes = "",
            releaseUrl = null,
            assetName = "",
            assetUrl = "",
            assetSizeBytes = null
        )
        _uiState.update { it.copy(installedUpdate = installed, showBanner = true) }
    }

    fun setAutoInstallNoticeEnabled(enabled: Boolean) {
        _uiState.update { it.copy(autoInstallNoticeEnabled = enabled) }
        viewModelScope.launch { updatePreferences.setAutoInstallNoticeEnabled(enabled) }
    }

    fun setAutoInstallEnabled(enabled: Boolean) {
        if (!BuildConfig.UPDATE_CHECK_ENABLED || BuildConfig.DANPLUS_FAMILY_LOCAL) return
        _uiState.update { it.copy(autoInstallEnabled = enabled) }
        viewModelScope.launch {
            updatePreferences.setAutoInstallEnabled(enabled)
            syncBackgroundJobs()
            if (enabled && downloadStore.pendingInstall() != null) {
                UpdateJobService.scheduleIdleInstall(context)
            }
        }
    }

    // Background checks run while the banner or automatic installs are on; the idle install job only with the latter.
    private fun syncBackgroundJobs() {
        if (!BuildConfig.UPDATE_CHECK_ENABLED || BuildConfig.IS_DEBUG_BUILD) return
        val state = _uiState.value
        if (state.updateBannerEnabled || state.autoInstallEnabled) {
            UpdateJobService.schedulePeriodicCheck(context)
        } else {
            UpdateJobService.cancelPeriodicCheck(context)
        }
        if (!state.autoInstallEnabled) UpdateJobService.cancelIdleInstall(context)
    }

    fun openUnknownSourcesSettings() {
        listOfNotNull(
            ApkInstaller.buildUnknownSourcesSettingsIntent(context),
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ).any { runCatching { context.startActivity(it) }.isSuccess }
    }
}
