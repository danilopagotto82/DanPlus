@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.data.simkl.SIMKL_RELEASE_ENABLED
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.local.MoreLikeThisSourcePreference
import com.nuvio.tv.data.local.TraktSettingsDataStore
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.simkl.SimklAuthScope
import com.nuvio.tv.data.simkl.SimklConnectionMode
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

@Composable
fun TrackingSettingsScreen(
    traktViewModel: TraktViewModel = hiltViewModel(),
    mdbListViewModel: MdbListTrackerViewModel = hiltViewModel(),
    weTrakrViewModel: WeTrakrTrackerViewModel = hiltViewModel(),
    trackingViewModel: TrackingSettingsViewModel = hiltViewModel(),
    simklViewModel: SimklSettingsViewModel = hiltViewModel(),
    onBackPress: () -> Unit
) {
    TrackingSettingsContent(
        traktViewModel = traktViewModel,
        trackingViewModel = trackingViewModel,
        mdbListViewModel = mdbListViewModel,
        weTrakrViewModel = weTrakrViewModel,
        simklViewModel = simklViewModel,
        standalone = true,
        onBackPress = onBackPress
    )
}

/** Shared controls; the Settings pane owns focus and Back when embedded. */
@Composable
internal fun TrackingSettingsContent(
    traktViewModel: TraktViewModel = hiltViewModel(),
    trackingViewModel: TrackingSettingsViewModel = hiltViewModel(),
    mdbListViewModel: MdbListTrackerViewModel = hiltViewModel(),
    floppyViewModel: FloppyTrackerViewModel = hiltViewModel(),
    weTrakrViewModel: WeTrakrTrackerViewModel = hiltViewModel(),
    simklViewModel: SimklSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    standalone: Boolean = false,
    onBackPress: (() -> Unit)? = null
) {
    val traktState by traktViewModel.uiState.collectAsStateWithLifecycle()
    val mdbListState by mdbListViewModel.uiState.collectAsStateWithLifecycle()
    val mdbListLibraryLists by mdbListViewModel.libraryLists.collectAsStateWithLifecycle()
    val floppyState by floppyViewModel.uiState.collectAsStateWithLifecycle()
    val weTrakrState by weTrakrViewModel.uiState.collectAsStateWithLifecycle()
    val weTrakrUpload by weTrakrViewModel.uploadState.collectAsStateWithLifecycle()
    val trackingState by trackingViewModel.uiState.collectAsStateWithLifecycle()
    val simklState by simklViewModel.uiState.collectAsStateWithLifecycle()
    val defaultTraktFocusRequester = remember { FocusRequester() }
    val traktFocusRequester = initialFocusRequester ?: defaultTraktFocusRequester
    val mdbListFocusRequester = remember { FocusRequester() }
    val floppyFocusRequester = remember { FocusRequester() }
    val weTrakrFocusRequester = remember { FocusRequester() }
    val libraryFocusRequester = remember { FocusRequester() }
    val watchProgressFocusRequester = remember { FocusRequester() }
    val continueWatchingFocusRequester = remember { FocusRequester() }
    val moreLikeThisFocusRequester = remember { FocusRequester() }

    var activeProvider by remember { mutableStateOf<TrackingProviderId?>(null) }
    var dismissOnConnected by remember { mutableStateOf<TrackingProviderId?>(null) }
    var disconnectProvider by remember { mutableStateOf<TrackingProviderId?>(null) }
    var simklOverlayOpen by remember { mutableStateOf(false) }
    var restoreFocusTarget by remember { mutableStateOf<TrackingFocusTarget?>(null) }
    var showLibrarySourceDialog by remember { mutableStateOf(false) }
    var showTransferFlow by remember { mutableStateOf(false) }
    var showWatchProgressDialog by remember { mutableStateOf(false) }
    var showDaysCapDialog by remember { mutableStateOf(false) }
    var showMoreLikeThisSourceDialog by remember { mutableStateOf(false) }
    var showMdbListLibraryListsDialog by remember { mutableStateOf(false) }
    var showWeTrakrDaysDialog by remember { mutableStateOf(false) }

    val hasOverlay = simklOverlayOpen || activeProvider != null ||
        disconnectProvider != null ||
        showLibrarySourceDialog ||
        showWatchProgressDialog ||
        showDaysCapDialog ||
        showMoreLikeThisSourceDialog ||
        showTransferFlow ||
        showMdbListLibraryListsDialog ||
        showWeTrakrDaysDialog ||
        weTrakrUpload != WeTrakrUploadUiState.Hidden

    BackHandler(enabled = onBackPress != null && !hasOverlay) {
        onBackPress?.invoke()
    }

    LaunchedEffect(standalone) {
        if (!standalone) return@LaunchedEffect
        delay(160L)
        runCatching { traktFocusRequester.requestFocus() }
    }

    LaunchedEffect(
        activeProvider,
        dismissOnConnected,
        traktState.mode,
        mdbListState.isConnected,
        floppyState.isConnected,
        weTrakrState.isConnected
    ) {
        val connected = when (dismissOnConnected) {
            TrackingProviderId.TRAKT -> traktState.mode == TraktConnectionMode.CONNECTED
            TrackingProviderId.SIMKL -> false
            TrackingProviderId.MDBLIST -> mdbListState.isConnected
            TrackingProviderId.FLOPPY -> floppyState.isConnected
            TrackingProviderId.WETRAKR -> weTrakrState.isConnected
            null -> false
        }
        if (activeProvider == dismissOnConnected && connected) {
            activeProvider = null
            dismissOnConnected = null
        }
    }

    LaunchedEffect(hasOverlay, restoreFocusTarget) {
        val target = restoreFocusTarget ?: return@LaunchedEffect
        if (hasOverlay) return@LaunchedEffect
        delay(120L)
        runCatching {
            when (target) {
                TrackingFocusTarget.TRAKT -> traktFocusRequester.requestFocus()
                TrackingFocusTarget.MDBLIST -> mdbListFocusRequester.requestFocus()
                TrackingFocusTarget.FLOPPY -> floppyFocusRequester.requestFocus()
                TrackingFocusTarget.WETRAKR -> weTrakrFocusRequester.requestFocus()
                TrackingFocusTarget.LIBRARY -> libraryFocusRequester.requestFocus()
                TrackingFocusTarget.WATCH_PROGRESS -> watchProgressFocusRequester.requestFocus()
                TrackingFocusTarget.CONTINUE_WATCHING -> continueWatchingFocusRequester.requestFocus()
                TrackingFocusTarget.MORE_LIKE_THIS -> moreLikeThisFocusRequester.requestFocus()
            }
        }
        restoreFocusTarget = null
    }

    val openProvider: (TrackingProviderId) -> Unit = open@{ provider ->
        if (provider == TrackingProviderId.SIMKL) return@open
        restoreFocusTarget = when (provider) {
            TrackingProviderId.TRAKT -> TrackingFocusTarget.TRAKT
            TrackingProviderId.SIMKL -> null
            TrackingProviderId.MDBLIST -> TrackingFocusTarget.MDBLIST
            TrackingProviderId.FLOPPY -> TrackingFocusTarget.FLOPPY
            TrackingProviderId.WETRAKR -> TrackingFocusTarget.WETRAKR
        }
        activeProvider = provider
        disconnectProvider = null
        when (provider) {
            TrackingProviderId.TRAKT -> {
                if (traktState.mode == TraktConnectionMode.CONNECTED) {
                    dismissOnConnected = null
                } else {
                    dismissOnConnected = provider
                    if (traktState.mode == TraktConnectionMode.DISCONNECTED && !traktState.isLoading) {
                        traktViewModel.onConnectClick()
                    }
                }
            }
            TrackingProviderId.SIMKL -> Unit
            TrackingProviderId.MDBLIST -> {
                if (mdbListState.isConnected) {
                    dismissOnConnected = null
                    mdbListViewModel.onAccountOpened()
                } else {
                    dismissOnConnected = provider
                    mdbListViewModel.onConnect()
                }
            }
            TrackingProviderId.FLOPPY -> {
                dismissOnConnected = if (floppyState.isConnected) null else provider
                floppyState.session?.takeUnless { floppyState.isConnected }?.let { floppyViewModel.onConnect(it.serverUrl) }
            }
            TrackingProviderId.WETRAKR -> {
                if (weTrakrState.isConnected) {
                    dismissOnConnected = null
                    weTrakrViewModel.onAccountOpened()
                } else {
                    dismissOnConnected = provider
                    weTrakrViewModel.onConnect()
                }
            }
        }
    }

    TrackingSettingsOverview(
        standalone = standalone,
        traktState = traktState,
        mdbListState = mdbListState,
        weTrakrState = weTrakrState,
        trackingState = trackingState,
        simklState = simklState,
        simklActions = SimklDialogActions(
            onConnect = simklViewModel::onConnect,
            onRetryPolling = simklViewModel::onRetryPolling,
            onSync = simklViewModel::onSyncNow,
            onCancel = simklViewModel::onCancel,
            onDisconnect = simklViewModel::onDisconnect
        ),
        onSimklOverlayChanged = { simklOverlayOpen = it },
        traktFocusRequester = traktFocusRequester,
        mdbListFocusRequester = mdbListFocusRequester,
        floppyState = floppyState,
        floppyFocusRequester = floppyFocusRequester,
        onFloppyClick = { openProvider(TrackingProviderId.FLOPPY) },
        weTrakrFocusRequester = weTrakrFocusRequester,
        libraryFocusRequester = libraryFocusRequester,
        watchProgressFocusRequester = watchProgressFocusRequester,
        continueWatchingFocusRequester = continueWatchingFocusRequester,
        moreLikeThisFocusRequester = moreLikeThisFocusRequester,
        onTraktClick = { openProvider(TrackingProviderId.TRAKT) },
        onMdbListClick = { openProvider(TrackingProviderId.MDBLIST) },
        onWeTrakrClick = { openProvider(TrackingProviderId.WETRAKR) },
        onWeTrakrDaysClick = { showWeTrakrDaysDialog = true },
        onWeTrakrUploadClick = weTrakrViewModel::onUploadOpened,
        onLibrarySourceClick = {
            restoreFocusTarget = TrackingFocusTarget.LIBRARY
            showLibrarySourceDialog = true
        },
        onTransferClick = {
            restoreFocusTarget = TrackingFocusTarget.LIBRARY
            showTransferFlow = true
        },
        onWatchProgressClick = {
            restoreFocusTarget = TrackingFocusTarget.WATCH_PROGRESS
            showWatchProgressDialog = true
        },
        onContinueWatchingWindowClick = {
            restoreFocusTarget = TrackingFocusTarget.CONTINUE_WATCHING
            showDaysCapDialog = true
        },
        onMoreLikeThisClick = {
            restoreFocusTarget = TrackingFocusTarget.MORE_LIKE_THIS
            showMoreLikeThisSourceDialog = true
        },
        mdbListLibraryLists = mdbListLibraryLists,
        onMdbListLibraryListsClick = {
            mdbListViewModel.onLibraryListsOpened()
            showMdbListLibraryListsDialog = true
        }
    )

    when (activeProvider) {
        TrackingProviderId.TRAKT -> {
            TraktAccountDialog(
                state = traktState,
                onStartConnection = traktViewModel::onConnectClick,
                onRetryPolling = traktViewModel::onRetryPolling,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.TRAKT
                },
                onDismiss = {
                    if (traktState.mode != TraktConnectionMode.CONNECTED) {
                        traktViewModel.onCancelDeviceFlow()
                    }
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.SIMKL -> Unit
        TrackingProviderId.MDBLIST -> {
            MdbListAccountDialog(
                state = mdbListState,
                onStartConnection = mdbListViewModel::onConnect,
                onRetryPolling = mdbListViewModel::onRetryPolling,
                onSync = mdbListViewModel::onSyncNow,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.MDBLIST
                },
                onDismiss = {
                    if (!mdbListState.isConnected) mdbListViewModel.onCancel()
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.FLOPPY -> {
            FloppyAccountDialog(
                state = floppyState,
                onConnect = floppyViewModel::onConnect,
                onConnectWithToken = floppyViewModel::onConnectWithToken,
                onShowStep = floppyViewModel::onShowStep,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.FLOPPY
                },
                onDismiss = {
                    if (!floppyState.isConnected) floppyViewModel.onCancel()
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        TrackingProviderId.WETRAKR -> {
            WeTrakrAccountDialog(
                state = weTrakrState,
                formatTime = weTrakrViewModel::formatTime,
                onStartConnection = weTrakrViewModel::onConnect,
                onRetryPolling = weTrakrViewModel::onRetryPolling,
                onSaveClientId = weTrakrViewModel::onSaveClientId,
                onSync = weTrakrViewModel::onSyncNow,
                onDisconnect = {
                    activeProvider = null
                    dismissOnConnected = null
                    disconnectProvider = TrackingProviderId.WETRAKR
                },
                onDismiss = {
                    if (!weTrakrState.isConnected) weTrakrViewModel.onCancel()
                    activeProvider = null
                    dismissOnConnected = null
                }
            )
        }
        null -> Unit
    }

    disconnectProvider?.let { provider ->
        NuvioDialog(
            onDismiss = {
                disconnectProvider = null
                activeProvider = provider
            },
            title = stringResource(
                when (provider) {
                    TrackingProviderId.TRAKT -> R.string.trakt_disconnect_title
                    TrackingProviderId.SIMKL -> R.string.simkl_disconnect_title
                    TrackingProviderId.MDBLIST -> R.string.mdblist_disconnect_title
                    TrackingProviderId.FLOPPY -> R.string.floppy_disconnect_title
                    TrackingProviderId.WETRAKR -> R.string.wetrakr_disconnect_title
                }
            ),
            subtitle = stringResource(
                when (provider) {
                    TrackingProviderId.TRAKT -> R.string.trakt_disconnect_subtitle
                    TrackingProviderId.SIMKL -> R.string.simkl_disconnect_subtitle
                    TrackingProviderId.MDBLIST -> R.string.mdblist_disconnect_subtitle
                    TrackingProviderId.FLOPPY -> R.string.floppy_disconnect_subtitle
                    TrackingProviderId.WETRAKR -> R.string.wetrakr_disconnect_subtitle
                }
            ),
            width = 520.dp,
            suppressFirstKeyUp = false
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = {
                        disconnectProvider = null
                        activeProvider = provider
                    }
                )
                SettingsDialogActionButton(
                    text = stringResource(R.string.trakt_disconnect),
                    onClick = {
                        disconnectProvider = null
                        when (provider) {
                            TrackingProviderId.TRAKT -> traktViewModel.onDisconnectClick()
                            TrackingProviderId.SIMKL -> Unit
                            TrackingProviderId.MDBLIST -> mdbListViewModel.onDisconnect()
                            TrackingProviderId.FLOPPY -> floppyViewModel.onDisconnect()
                            TrackingProviderId.WETRAKR -> weTrakrViewModel.onDisconnect()
                        }
                    },
                    primary = true
                )
            }
        }
    }

    if (showTransferFlow) {
        LibraryTransferFlow(
            availableModes = trackingState.availableLibrarySourceModes,
            onDismiss = { showTransferFlow = false }
        )
    }

    if (showLibrarySourceDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_library_source_dialog_title),
            subtitle = stringResource(R.string.tracking_library_source_dialog_subtitle),
            options = trackingState.availableLibrarySourceModes.map { mode ->
                SettingsPickerOption(mode, librarySourceLabel(mode))
            },
            selectedValue = trackingState.librarySourceMode,
            onOptionSelected = { mode ->
                trackingViewModel.selectLibrarySourceMode(mode)
                showLibrarySourceDialog = false
            },
            onDismiss = { showLibrarySourceDialog = false },
            width = 620.dp,
            maxHeight = 340.dp
        )
    }

    if (showWatchProgressDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_watch_progress_dialog_title),
            subtitle = stringResource(R.string.tracking_watch_progress_dialog_subtitle),
            options = trackingState.availableWatchProgressSources.map { source ->
                SettingsPickerOption(source, watchProgressSourceLabel(source))
            },
            selectedValue = trackingState.watchProgressSource,
            onOptionSelected = { source ->
                trackingViewModel.selectWatchProgressSource(source)
                showWatchProgressDialog = false
            },
            onDismiss = { showWatchProgressDialog = false },
            width = 660.dp,
            maxHeight = 360.dp
        )
    }

    if (showDaysCapDialog) {
        val options = remember {
            listOf(
                14,
                30,
                60,
                90,
                180,
                365,
                TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL
            )
        }
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_cw_window_title),
            subtitle = stringResource(R.string.trakt_cw_window_subtitle),
            options = options.map { days ->
                SettingsPickerOption(days, continueWatchingWindowLabel(days))
            },
            selectedValue = traktState.continueWatchingDaysCap,
            onOptionSelected = { days ->
                traktViewModel.onContinueWatchingDaysCapSelected(days)
                showDaysCapDialog = false
            },
            onDismiss = { showDaysCapDialog = false },
            width = 620.dp,
            maxHeight = 420.dp
        )
    }

    if (showMoreLikeThisSourceDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_more_like_this_source_dialog_title),
            subtitle = stringResource(R.string.trakt_more_like_this_source_dialog_subtitle),
            options = listOf(
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.TRAKT,
                    stringResource(R.string.trakt_more_like_this_source_trakt)
                ),
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.TMDB,
                    stringResource(R.string.trakt_more_like_this_source_tmdb)
                ),
                SettingsPickerOption(
                    MoreLikeThisSourcePreference.WETRAKR,
                    stringResource(R.string.wetrakr_name)
                )
            ),
            selectedValue = traktState.moreLikeThisSource.takeUnless { it == MoreLikeThisSourcePreference.SIMKL }
                ?: MoreLikeThisSourcePreference.TMDB,
            onOptionSelected = { source ->
                traktViewModel.onMoreLikeThisSourceSelected(source)
                showMoreLikeThisSourceDialog = false
            },
            onDismiss = { showMoreLikeThisSourceDialog = false },
            width = 620.dp,
            maxHeight = 320.dp
        )
    }

    WeTrakrUploadDialog(
        state = weTrakrUpload,
        onConfirm = weTrakrViewModel::onUploadConfirmed,
        onDismiss = weTrakrViewModel::onUploadDismissed
    )

    if (showWeTrakrDaysDialog) {
        val options = remember { listOf(14, 30, 60, 90, 180, 365, TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) }
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.trakt_cw_window_title),
            subtitle = stringResource(R.string.wetrakr_cw_window_subtitle),
            options = options.map { days -> SettingsPickerOption(days, continueWatchingWindowLabel(days)) },
            selectedValue = weTrakrState.continueWatchingDays.toCapValue(),
            onOptionSelected = { days ->
                weTrakrViewModel.onContinueWatchingDays(if (days == TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) 0 else days)
                showWeTrakrDaysDialog = false
            },
            onDismiss = { showWeTrakrDaysDialog = false },
            width = 620.dp,
            maxHeight = 420.dp
        )
    }

    if (showMdbListLibraryListsDialog) {
        MdbListLibraryListsDialog(
            state = mdbListLibraryLists,
            onToggle = mdbListViewModel::onToggleLibraryList,
            onDismiss = { showMdbListLibraryListsDialog = false }
        )
    }


}

@Composable
internal fun TrackingSettingsOverview(
    standalone: Boolean = true,
    traktState: TraktUiState,
    mdbListState: MdbListTrackerUiState,
    weTrakrState: WeTrakrTrackerUiState = WeTrakrTrackerUiState(),
    trackingState: TrackingSettingsUiState,
    traktFocusRequester: FocusRequester,
    mdbListFocusRequester: FocusRequester,
    floppyState: FloppyTrackerUiState = FloppyTrackerUiState(),
    floppyFocusRequester: FocusRequester = remember { FocusRequester() },
    onFloppyClick: () -> Unit = {},
    weTrakrFocusRequester: FocusRequester = FocusRequester(),
    libraryFocusRequester: FocusRequester,
    watchProgressFocusRequester: FocusRequester,
    continueWatchingFocusRequester: FocusRequester,
    moreLikeThisFocusRequester: FocusRequester,
    onTraktClick: () -> Unit,
    onMdbListClick: () -> Unit,
    onWeTrakrClick: () -> Unit = {},
    onWeTrakrDaysClick: () -> Unit = {},
    onWeTrakrUploadClick: () -> Unit = {},
    onLibrarySourceClick: () -> Unit,
    onTransferClick: () -> Unit = {},
    onWatchProgressClick: () -> Unit,
    onContinueWatchingWindowClick: () -> Unit,
    onMoreLikeThisClick: () -> Unit,
    mdbListLibraryLists: MdbListLibraryListsUiState = MdbListLibraryListsUiState(),
    onMdbListLibraryListsClick: () -> Unit = {},
    simklState: SimklSettingsUiState = SimklSettingsUiState(),
    simklFocusRequester: FocusRequester = remember { FocusRequester() },
    simklActions: SimklDialogActions? = null,
    onSimklOverlayChanged: (Boolean) -> Unit = {},
    simklEnabled: Boolean = SIMKL_RELEASE_ENABLED
) {
    var showSimklAccount by remember { mutableStateOf(false) }
    var confirmSimklDisconnect by remember { mutableStateOf(false) }
    var simklDialogOwner by remember { mutableStateOf<SimklAuthScope?>(null) }
    var restoreSimklFocus by remember { mutableStateOf(false) }
    val simklOverlayOpen = showSimklAccount || confirmSimklDisconnect

    LaunchedEffect(simklOverlayOpen) {
        onSimklOverlayChanged(simklOverlayOpen)
        if (!simklOverlayOpen && restoreSimklFocus) {
            delay(120L)
            runCatching { simklFocusRequester.requestFocus() }
            restoreSimklFocus = false
        }
    }

    LaunchedEffect(simklOverlayOpen, simklState.owner) {
        if (!simklOverlayOpen) return@LaunchedEffect
        if (simklDialogOwner == null && showSimklAccount) {
            simklDialogOwner = simklState.owner
        } else if (simklDialogOwner != simklState.owner) {
            showSimklAccount = false
            confirmSimklDisconnect = false
        }
    }

    if (simklEnabled && simklActions != null && showSimklAccount &&
        (simklDialogOwner == null || simklDialogOwner == simklState.owner)
    ) {
        SimklAccountDialog(
            state = simklState,
            onStartConnection = { simklActions.onConnect(simklDialogOwner) },
            onRetryPolling = { simklActions.onRetryPolling(simklDialogOwner) },
            onSync = { simklActions.onSync(simklDialogOwner) },
            onDisconnect = {
                showSimklAccount = false
                confirmSimklDisconnect = true
            },
            onDismiss = {
                if (simklState.mode != SimklConnectionMode.CONNECTED) simklActions.onCancel(simklDialogOwner)
                showSimklAccount = false
            }
        )
    }

    if (simklEnabled && simklActions != null && confirmSimklDisconnect) {
        val reopenAccount = {
            confirmSimklDisconnect = false
            showSimklAccount = true
        }
        NuvioDialog(
            onDismiss = reopenAccount,
            title = stringResource(R.string.simkl_disconnect_title),
            subtitle = stringResource(R.string.simkl_disconnect_subtitle),
            width = 520.dp,
            suppressFirstKeyUp = false
        ) {
            SettingsDialogActionRow {
                SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = reopenAccount)
                SettingsDialogActionButton(
                    text = stringResource(R.string.trakt_disconnect),
                    onClick = {
                        confirmSimklDisconnect = false
                        simklDialogOwner?.let(simklActions.onDisconnect)
                    },
                    primary = true
                )
            }
        }
    }

    val listState = rememberLazyListState()
    val traktPresentation = traktConnectionPresentation(traktState)
    val simklPresentation = simklConnectionPresentation(simklState)
    val mdbListPresentation = mdbListConnectionPresentation(mdbListState)
    val floppyPresentation = floppyConnectionPresentation(floppyState)
    val weTrakrPresentation = weTrakrConnectionPresentation(weTrakrState)
    val traktConnected = traktState.mode == TraktConnectionMode.CONNECTED
    val traktProgressActive = trackingState.watchProgressSource == WatchProgressSource.TRAKT

    val content: @Composable () -> Unit = {
        SettingsJumpScroll(listState, SettingsCategory.TRACKING)
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsDetailHeader(
                title = stringResource(R.string.settings_tracking_title),
                subtitle = stringResource(R.string.settings_tracking_description)
            )
            Box(modifier = Modifier.weight(1f)) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(TrackingSettingsTestTags.OVERVIEW_LIST),
                    contentPadding = PaddingValues(bottom = NuvioTheme.spacing.md),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    item(key = "tracking_accounts") {
                        SettingsGroupCard(
                            title = stringResource(R.string.tracking_accounts_title),
                            subtitle = stringResource(R.string.tracking_accounts_subtitle)
                        ) {
                            SettingsActionRow(
                                title = stringResource(R.string.trakt_name),
                                subtitle = traktPresentation.subtitle,
                                value = traktPresentation.value,
                                valueColor = traktPresentation.color,
                                leadingRawIconRes = R.raw.trakt_tv_favicon,
                                leadingArtworkSize = 40.dp,
                                onClick = onTraktClick,
                                modifier = Modifier
                                    .focusRequester(traktFocusRequester)
                                    .testTag(TrackingSettingsTestTags.TRAKT_PROVIDER)
                            )
                            if (simklEnabled) {
                                SettingsActionRow(
                                    title = stringResource(R.string.simkl_name),
                                    subtitle = simklPresentation.subtitle,
                                    value = simklPresentation.value,
                                    valueColor = simklPresentation.color,
                                    leadingRawIconRes = R.raw.simkl_tv_glyph,
                                    leadingArtworkSize = 40.dp,
                                    onClick = {
                                        if (simklActions != null) {
                                            simklDialogOwner = simklState.owner
                                            restoreSimklFocus = true
                                            showSimklAccount = true
                                        }
                                    },
                                    modifier = Modifier
                                        .focusRequester(simklFocusRequester)
                                        .testTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
                                )
                            }
                            // POLISH-15: MDBList account connection HOLD; integration hub remains available.
                            if (false) {
                            SettingsActionRow(
                                title = stringResource(R.string.mdblist_name),
                                subtitle = mdbListPresentation.subtitle,
                                value = mdbListPresentation.value,
                                valueColor = mdbListPresentation.color,
                                leadingRawIconRes = R.raw.mdblist_logo,
                                leadingArtworkSize = 40.dp,
                                onClick = onMdbListClick,
                                modifier = Modifier
                                    .focusRequester(mdbListFocusRequester)
                                    .testTag(TrackingSettingsTestTags.MDBLIST_PROVIDER)
                            )
                            }
                            SettingsActionRow(
                                title = stringResource(R.string.floppy_name),
                                subtitle = floppyPresentation.subtitle,
                                value = floppyPresentation.value,
                                valueColor = floppyPresentation.color,
                                leadingRawIconRes = R.raw.floppy_logo,
                                leadingArtworkSize = 40.dp,
                                onClick = onFloppyClick,
                                modifier = Modifier
                                    .focusRequester(floppyFocusRequester)
                                    .testTag(TrackingSettingsTestTags.FLOPPY_PROVIDER)
                            )
                            SettingsActionRow(
                                title = stringResource(R.string.wetrakr_name),
                                subtitle = weTrakrPresentation.subtitle,
                                value = weTrakrPresentation.value,
                                valueColor = weTrakrPresentation.color,
                                leadingRawIconRes = R.raw.wetrakr_icon,
                                leadingArtworkSize = 40.dp,
                                onClick = onWeTrakrClick,
                                modifier = Modifier
                                    .focusRequester(weTrakrFocusRequester)
                                    .testTag(TrackingSettingsTestTags.WETRAKR_PROVIDER)
                            )
                        }
                    }
                    item(key = "tracking_sources") {
                        SettingsGroupCard(
                            title = stringResource(R.string.tracking_sources_title),
                            subtitle = stringResource(R.string.tracking_sources_subtitle)
                        ) {
                            SettingsActionRow(
                                title = stringResource(R.string.trakt_library_source_title),
                                subtitle = stringResource(R.string.trakt_library_source_subtitle),
                                value = librarySourceLabel(trackingState.librarySourceMode),
                                enabled = trackingState.isReady,
                                onClick = onLibrarySourceClick,
                                modifier = Modifier
                                    .focusRequester(libraryFocusRequester)
                                    .testTag(TrackingSettingsTestTags.LIBRARY_SOURCE)
                            )
                            SettingsActionRow(
                                title = stringResource(R.string.library_transfer_row_title),
                                subtitle = stringResource(R.string.library_transfer_row_subtitle),
                                enabled = trackingState.isReady,
                                onClick = onTransferClick
                            )
                            SettingsActionRow(
                                title = stringResource(R.string.trakt_watch_progress_title),
                                subtitle = stringResource(R.string.trakt_watch_progress_subtitle),
                                value = watchProgressSourceLabel(trackingState.watchProgressSource),
                                enabled = trackingState.isReady,
                                onClick = onWatchProgressClick,
                                modifier = Modifier
                                    .focusRequester(watchProgressFocusRequester)
                                    .testTag(TrackingSettingsTestTags.WATCH_PROGRESS_SOURCE)
                            )
                            if (traktConnected || weTrakrState.isConnected) {
                                SettingsActionRow(
                                    title = stringResource(R.string.trakt_more_like_this_source_title),
                                    subtitle = stringResource(R.string.trakt_more_like_this_source_subtitle),
                                    value = moreLikeThisSourceLabel(traktState.moreLikeThisSource),
                                    enabled = true,
                                    onClick = onMoreLikeThisClick,
                                    modifier = Modifier
                                        .focusRequester(moreLikeThisFocusRequester)
                                        .testTag(TrackingSettingsTestTags.MORE_LIKE_THIS)
                                )
                            }
                        }
                    }
                    if (traktConnected) {
                        item(key = "tracking_trakt_features") {
                            SettingsGroupCard(
                                title = stringResource(R.string.tracking_trakt_features_title),
                                subtitle = stringResource(R.string.tracking_trakt_features_subtitle)
                            ) {
                                SettingsActionRow(
                                    title = stringResource(R.string.trakt_continue_watching_window),
                                    subtitle = if (!traktProgressActive) {
                                        stringResource(R.string.tracking_trakt_progress_required)
                                    } else {
                                        stringResource(R.string.trakt_continue_watching_subtitle)
                                    },
                                    value = continueWatchingWindowLabel(traktState.continueWatchingDaysCap),
                                    enabled = traktProgressActive,
                                    onClick = onContinueWatchingWindowClick,
                                    modifier = Modifier
                                        .focusRequester(continueWatchingFocusRequester)
                                        .testTag(TrackingSettingsTestTags.CONTINUE_WATCHING)
                                )
                            }
                        }
                    }
                    if (weTrakrState.isConnected) {
                        item(key = "tracking_wetrakr_features") {
                            SettingsGroupCard(
                                title = stringResource(R.string.tracking_wetrakr_features_title),
                                subtitle = stringResource(R.string.tracking_wetrakr_features_subtitle)
                            ) {
                                SettingsActionRow(
                                    title = stringResource(R.string.wetrakr_upload_title),
                                    subtitle = stringResource(R.string.wetrakr_upload_subtitle),
                                    onClick = onWeTrakrUploadClick,
                                    modifier = Modifier.testTag(TrackingSettingsTestTags.WETRAKR_UPLOAD)
                                )
                                SettingsActionRow(
                                    title = stringResource(R.string.trakt_continue_watching_window),
                                    subtitle = stringResource(R.string.wetrakr_continue_watching_subtitle),
                                    value = continueWatchingWindowLabel(weTrakrState.continueWatchingDays.toCapValue()),
                                    onClick = onWeTrakrDaysClick,
                                    modifier = Modifier.testTag(TrackingSettingsTestTags.WETRAKR_CONTINUE_WATCHING)
                                )
                            }
                        }
                    }
                    if (mdbListState.isConnected) {
                        item(key = "tracking_mdblist_features") {
                            SettingsGroupCard(
                                title = stringResource(R.string.tracking_mdblist_features_title),
                                subtitle = stringResource(R.string.tracking_mdblist_features_subtitle)
                            ) {
                                SettingsActionRow(
                                    title = stringResource(R.string.mdblist_library_lists),
                                    subtitle = stringResource(R.string.mdblist_library_lists_description),
                                    value = mdbListLibraryLists.lists.takeIf { it.isNotEmpty() }?.let { lists ->
                                        stringResource(R.string.mdblist_library_lists_summary, lists.count { it.visible }, lists.size)
                                    },
                                    onClick = onMdbListLibraryListsClick,
                                    modifier = Modifier.testTag(TrackingSettingsTestTags.MDBLIST_LIBRARY_LISTS)
                                )
                            }
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = listState)
            }
        }
    }
    if (standalone) {
        SettingsStandaloneScaffold(
            title = stringResource(R.string.settings_tracking_title),
            subtitle = stringResource(R.string.settings_tracking_description),
            classicContainer = false
        ) { content() }
    } else {
        content()
    }
}

internal data class SimklDialogActions(
    val onConnect: (SimklAuthScope?) -> Unit = {},
    val onRetryPolling: (SimklAuthScope?) -> Unit = {},
    val onSync: (SimklAuthScope?) -> Unit = {},
    val onCancel: (SimklAuthScope?) -> Unit = {},
    val onDisconnect: (SimklAuthScope) -> Unit = {}
)

private data class TrackingConnectionPresentation(
    val subtitle: String,
    val value: String,
    val color: Color
)

@Composable
private fun traktConnectionPresentation(state: TraktUiState): TrackingConnectionPresentation {
    return when {
        state.isLoading && state.mode != TraktConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_connecting_provider, stringResource(R.string.trakt_name)),
            value = stringResource(R.string.tracking_status_connecting),
            color = NuvioTheme.colors.Info
        )
        state.mode == TraktConnectionMode.CONNECTED -> TrackingConnectionPresentation(
            subtitle = stringResource(
                R.string.trakt_connected_as,
                state.username ?: stringResource(R.string.trakt_user_fallback)
            ),
            value = stringResource(R.string.tracking_status_connected),
            color = NuvioTheme.colors.Success
        )
        state.mode == TraktConnectionMode.AWAITING_APPROVAL -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.tracking_finish_connection),
            value = stringResource(R.string.tracking_status_waiting),
            color = NuvioTheme.colors.Warning
        )
        else -> TrackingConnectionPresentation(
            subtitle = stringResource(R.string.trakt_description),
            value = stringResource(R.string.tracking_status_disconnected),
            color = NuvioTheme.colors.TextSecondary
        )
    }
}


@Composable
private fun simklConnectionPresentation(state: SimklSettingsUiState): TrackingConnectionPresentation = when {
    !state.credentialsConfigured -> TrackingConnectionPresentation(
        stringResource(R.string.simkl_missing_credentials),
        stringResource(R.string.tracking_status_disconnected), NuvioTheme.colors.Warning
    )
    state.mode == SimklConnectionMode.CONNECTED -> TrackingConnectionPresentation(
        stringResource(R.string.simkl_connected_as, state.username ?: stringResource(R.string.simkl_user_fallback)),
        stringResource(R.string.tracking_status_connected), NuvioTheme.colors.Success
    )
    state.mode == SimklConnectionMode.AWAITING_APPROVAL -> TrackingConnectionPresentation(
        stringResource(R.string.tracking_finish_connection),
        stringResource(R.string.tracking_status_waiting), NuvioTheme.colors.Warning
    )
    state.isLoading -> TrackingConnectionPresentation(
        stringResource(R.string.tracking_connecting_provider, stringResource(R.string.simkl_name)),
        stringResource(R.string.tracking_status_connecting), NuvioTheme.colors.Info
    )
    else -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.simkl_description),
        stringResource(R.string.tracking_status_disconnected), NuvioTheme.colors.TextSecondary
    )
}

@Composable
private fun floppyConnectionPresentation(state: FloppyTrackerUiState): TrackingConnectionPresentation = when {
    state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.floppy_connected_to, state.serverLabel.orEmpty()),
        stringResource(R.string.tracking_status_connected), NuvioTheme.colors.Success
    )
    state.session != null -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.tracking_finish_connection),
        stringResource(R.string.tracking_status_waiting), NuvioTheme.colors.Warning
    )
    else -> TrackingConnectionPresentation(
        stringResource(R.string.floppy_tracking_description),
        stringResource(R.string.tracking_status_disconnected), NuvioTheme.colors.TextSecondary
    )
}

@Composable
private fun mdbListConnectionPresentation(state: MdbListTrackerUiState): TrackingConnectionPresentation = when {
    state.isLoading && !state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.tracking_connecting_provider, stringResource(R.string.mdblist_name)),
        stringResource(R.string.tracking_status_connecting), NuvioTheme.colors.Info
    )
    state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.mdblist_connected_as, state.username ?: stringResource(R.string.mdblist_account_fallback)),
        stringResource(R.string.tracking_status_connected), NuvioTheme.colors.Success
    )
    state.session != null -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.tracking_finish_connection),
        stringResource(R.string.tracking_status_waiting), NuvioTheme.colors.Warning
    )
    else -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.mdblist_tracking_description),
        stringResource(R.string.tracking_status_disconnected), NuvioTheme.colors.TextSecondary
    )
}

@Composable
private fun weTrakrConnectionPresentation(state: WeTrakrTrackerUiState): TrackingConnectionPresentation = when {
    state.isLoading && !state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.tracking_connecting_provider, stringResource(R.string.wetrakr_name)),
        stringResource(R.string.tracking_status_connecting), NuvioTheme.colors.Info
    )
    state.isConnected && state.pausedUntilEpochMs != null -> TrackingConnectionPresentation(
        stringResource(R.string.wetrakr_daily_limit_row, weTrakrTime(state.pausedUntilEpochMs)),
        stringResource(R.string.wetrakr_status_paused), NuvioTheme.colors.Warning
    )
    state.isConnected -> TrackingConnectionPresentation(
        stringResource(R.string.wetrakr_connected_as, state.username ?: stringResource(R.string.wetrakr_account_fallback)),
        stringResource(R.string.tracking_status_connected), NuvioTheme.colors.Success
    )
    state.session != null -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.tracking_finish_connection),
        stringResource(R.string.tracking_status_waiting), NuvioTheme.colors.Warning
    )
    else -> TrackingConnectionPresentation(
        state.errorMessage ?: stringResource(R.string.wetrakr_tracking_description),
        stringResource(R.string.tracking_status_disconnected), NuvioTheme.colors.TextSecondary
    )
}

private fun weTrakrTime(epochMs: Long): String = java.time.format.DateTimeFormatter
    .ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    .withZone(java.time.ZoneId.systemDefault())
    .format(java.time.Instant.ofEpochMilli(epochMs))

private fun Int.toCapValue(): Int = if (this <= 0) TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL else this

@Composable
private fun watchProgressSourceLabel(source: WatchProgressSource): String = when (source) {
    WatchProgressSource.TRAKT -> stringResource(R.string.trakt_name)
    WatchProgressSource.SIMKL -> stringResource(R.string.simkl_name)
    WatchProgressSource.MDBLIST -> stringResource(R.string.mdblist_name)
    WatchProgressSource.WETRAKR -> stringResource(R.string.wetrakr_name)
    WatchProgressSource.NUVIO_SYNC -> stringResource(R.string.trakt_watch_progress_source_nuvio)
}

@Composable
private fun librarySourceLabel(mode: LibrarySourceMode): String = when (mode) {
    LibrarySourceMode.TRAKT -> stringResource(R.string.trakt_name)
    LibrarySourceMode.SIMKL -> stringResource(R.string.simkl_name)
    LibrarySourceMode.MDBLIST -> stringResource(R.string.mdblist_name)
    LibrarySourceMode.WETRAKR -> stringResource(R.string.wetrakr_name)
    LibrarySourceMode.LOCAL -> stringResource(R.string.trakt_library_source_nuvio)
}

@Composable
private fun moreLikeThisSourceLabel(source: MoreLikeThisSourcePreference): String = when (source) {
    MoreLikeThisSourcePreference.TRAKT -> stringResource(R.string.trakt_name)
    MoreLikeThisSourcePreference.TMDB -> stringResource(R.string.trakt_more_like_this_source_tmdb)
    MoreLikeThisSourcePreference.SIMKL -> stringResource(R.string.trakt_more_like_this_source_simkl)
    MoreLikeThisSourcePreference.WETRAKR -> stringResource(R.string.wetrakr_name)
}

@Composable
private fun continueWatchingWindowLabel(days: Int): String {
    return if (days == TraktSettingsDataStore.CONTINUE_WATCHING_DAYS_CAP_ALL) {
        stringResource(R.string.trakt_all_history)
    } else {
        stringResource(R.string.trakt_days_format, days)
    }
}


private enum class TrackingFocusTarget {
    TRAKT,
    MDBLIST,
    FLOPPY,
    WETRAKR,
    LIBRARY,
    WATCH_PROGRESS,
    CONTINUE_WATCHING,
    MORE_LIKE_THIS
}

internal object TrackingSettingsTestTags {
    const val OVERVIEW_LIST = "tracking_overview_list"
    const val TRAKT_PROVIDER = "tracking_provider_trakt"
    const val SIMKL_PROVIDER = "tracking_provider_simkl"
    const val MDBLIST_PROVIDER = "tracking_provider_mdblist"
    const val FLOPPY_PROVIDER = "tracking_provider_floppy"
    const val WETRAKR_PROVIDER = "tracking_provider_wetrakr"
    const val WETRAKR_CONTINUE_WATCHING = "tracking_wetrakr_continue_watching"
    const val WETRAKR_UPLOAD = "tracking_wetrakr_upload"
    const val MDBLIST_LIBRARY_LISTS = "tracking_mdblist_library_lists"
    const val LIBRARY_SOURCE = "tracking_source_library"
    const val WATCH_PROGRESS_SOURCE = "tracking_source_watch_progress"
    const val CONTINUE_WATCHING = "tracking_trakt_continue_watching"
    const val MORE_LIKE_THIS = "tracking_trakt_more_like_this"
}
