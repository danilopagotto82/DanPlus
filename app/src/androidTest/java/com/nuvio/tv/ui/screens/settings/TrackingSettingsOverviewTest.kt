package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.data.local.WatchProgressSource
import com.nuvio.tv.data.simkl.SimklAuthScope
import com.nuvio.tv.data.simkl.SimklConnectionMode
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackingSettingsOverviewTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun releaseHidesSimklEvenWithPreviouslyConnectedAccount() {
        setOverview(
            simklState = SimklSettingsUiState(mode = SimklConnectionMode.CONNECTED, username = "legacy"),
            simklEnabled = false
        )
        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER).assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER).assertIsDisplayed()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MDBLIST_PROVIDER).assertDoesNotExist()
    }

    @Test
    fun providerRowsAreOrderedAndShowDisconnectedStatus() {
        setOverview()

        composeRule.onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER).assertIsDisplayed()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.simkl_description)).assertIsDisplayed()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MDBLIST_PROVIDER).assertDoesNotExist()
        val disconnected = hasText(context.getString(R.string.tracking_status_disconnected))
        composeRule.onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER).assert(disconnected)
        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER).assert(disconnected)

        val traktTop = composeRule
            .onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER)
            .fetchSemanticsNode()
            .boundsInRoot
            .top

        val simklTop = composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(traktTop < simklTop)
    }

    @Test
    fun connectedProviderRowsShowUsernamesAndStatus() {
        setOverview(
            traktState = TraktUiState(
                mode = TraktConnectionMode.CONNECTED,
                username = "trakt-user"
            ),
            mdbListState = MdbListTrackerUiState(isConnected = true, username = "mdb-user"),
            trackingState = TrackingSettingsUiState(
                connectedProviderIds = setOf(
                    TrackingProviderId.TRAKT,
                    TrackingProviderId.MDBLIST
                ),
                isReady = true
            )
        )

        composeRule.onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER)
            .assert(hasText(context.getString(R.string.tracking_status_connected)))
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MDBLIST_PROVIDER).assertDoesNotExist()
        composeRule.onNodeWithText(
            context.getString(R.string.trakt_connected_as, "trakt-user")
        ).assertIsDisplayed()
        composeRule.onNodeWithText(
            context.getString(R.string.mdblist_connected_as, "mdb-user")
        ).assertDoesNotExist()
    }

    @Test
    fun connectedMdbListAccountStaysHiddenAndPreservesSelectedWatchSource() {
        setOverview(
            mdbListState = MdbListTrackerUiState(isConnected = true, username = "mdb-viewer"),
            trackingState = TrackingSettingsUiState(
                watchProgressSource = WatchProgressSource.MDBLIST,
                connectedProviderIds = setOf(TrackingProviderId.MDBLIST), isReady = true
            )
        )
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MDBLIST_PROVIDER).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.mdblist_connected_as, "mdb-viewer")).assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.OVERVIEW_LIST).performScrollToIndex(1)
        composeRule.onNodeWithTag(TrackingSettingsTestTags.WATCH_PROGRESS_SOURCE).assertIsEnabled()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.LIBRARY_SOURCE).assertIsEnabled()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.CONTINUE_WATCHING).assertDoesNotExist()
    }

    @Test
    fun disconnectedTraktHidesItsProviderFeatures() {
        setOverview()

        composeRule.onNodeWithTag(TrackingSettingsTestTags.CONTINUE_WATCHING).assertDoesNotExist()
        composeRule.onNodeWithTag("tracking_trakt_comments").assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MORE_LIKE_THIS).assertDoesNotExist()
    }

    @Test
    fun connectedTraktRequiresTraktProgressOnlyForContinueWatchingWindow() {
        setOverview(
            traktState = TraktUiState(mode = TraktConnectionMode.CONNECTED),
            trackingState = TrackingSettingsUiState(
                watchProgressSource = WatchProgressSource.NUVIO_SYNC,
                connectedProviderIds = setOf(TrackingProviderId.TRAKT),
                isReady = true
            )
        )
        scrollToTraktFeatures()

        composeRule.onNodeWithTag(TrackingSettingsTestTags.CONTINUE_WATCHING)
            .assertIsNotEnabled()
        composeRule.onNodeWithTag("tracking_trakt_comments")
            .assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MORE_LIKE_THIS)
            .assertIsEnabled()
    }

    @Test
    fun TraktProgressEnablesEveryConnectedTraktFeature() {
        setOverview(
            traktState = TraktUiState(mode = TraktConnectionMode.CONNECTED),
            trackingState = TrackingSettingsUiState(
                watchProgressSource = WatchProgressSource.TRAKT,
                librarySourceMode = LibrarySourceMode.TRAKT,
                connectedProviderIds = setOf(TrackingProviderId.TRAKT),
                isReady = true
            )
        )
        scrollToTraktFeatures()

        composeRule.onNodeWithTag(TrackingSettingsTestTags.CONTINUE_WATCHING)
            .assertIsEnabled()
        composeRule.onNodeWithTag("tracking_trakt_comments")
            .assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MORE_LIKE_THIS)
            .assertIsEnabled()
    }

    @Test
    fun remoteFocusSkipsMdbListFromSimklToFloppy() {
        lateinit var traktFocusRequester: FocusRequester
        composeRule.setContent {
            NuvioTheme {
                traktFocusRequester = remember { FocusRequester() }
                TrackingSettingsOverview(
                    simklEnabled = true,
                    traktState = TraktUiState(),
                    mdbListState = MdbListTrackerUiState(),
                    trackingState = TrackingSettingsUiState(isReady = true),
                    traktFocusRequester = traktFocusRequester,
                    mdbListFocusRequester = remember { FocusRequester() },
                    libraryFocusRequester = remember { FocusRequester() },
                    watchProgressFocusRequester = remember { FocusRequester() },
                    continueWatchingFocusRequester = remember { FocusRequester() },
                    moreLikeThisFocusRequester = remember { FocusRequester() },
                    onTraktClick = {},
                    onMdbListClick = {},
                    onLibrarySourceClick = {},
                    onWatchProgressClick = {},
                    onContinueWatchingWindowClick = {},
                    onMoreLikeThisClick = {},
                )
            }
        }
        composeRule.runOnIdle {
            traktFocusRequester.requestFocus()
        }

        composeRule.onNodeWithTag(TrackingSettingsTestTags.TRAKT_PROVIDER)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithTag(TrackingSettingsTestTags.MDBLIST_PROVIDER).assertDoesNotExist()
        composeRule.onNodeWithTag(TrackingSettingsTestTags.FLOPPY_PROVIDER).assertIsFocused()
    }

    @Test
    fun simklRowShowsMissingCredentials() {
        setOverview(simklState = SimklSettingsUiState(credentialsConfigured = false))

        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER).assertIsEnabled()
        composeRule.onNodeWithText(context.getString(R.string.simkl_missing_credentials)).assertIsDisplayed()
    }

    @Test
    fun simklRowShowsConnectedAccount() {
        setOverview(simklState = SimklSettingsUiState(mode = SimklConnectionMode.CONNECTED, username = "simkl-viewer"))

        composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
            .assert(hasText(context.getString(R.string.tracking_status_connected)))
        composeRule.onNodeWithText(context.getString(R.string.simkl_connected_as, "simkl-viewer")).assertIsDisplayed()
    }

    @Test
    fun simklRowShowsPendingAuthorization() {
        setOverview(simklState = SimklSettingsUiState(mode = SimklConnectionMode.AWAITING_APPROVAL))

        composeRule.onNodeWithText(context.getString(R.string.tracking_status_waiting)).assertIsDisplayed()
    }

    @Test
    fun disconnectedDeviceAuthorizationShowsRetryAction() {
        composeRule.setContent {
            NuvioTheme {
                TraktAccountDialog(
                    state = TraktUiState(),
                    onStartConnection = {},
                    onRetryPolling = {},
                    onDisconnect = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText(context.getString(R.string.action_retry)).assertExists()
    }

    @Test
    fun awaitingDeviceAuthorizationShowsCodeAndCancelAction() {
        composeRule.setContent {
            NuvioTheme {
                TraktAccountDialog(
                    state = TraktUiState(
                        mode = TraktConnectionMode.AWAITING_APPROVAL,
                        deviceUserCode = "ABCD1234",
                        verificationUrl = "https://trakt.tv/activate",
                        deviceCodeExpiresAtMillis = System.currentTimeMillis() + 60_000L
                    ),
                    onStartConnection = {},
                    onRetryPolling = {},
                    onDisconnect = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("ABCD1234").assertExists()
        composeRule.onNodeWithText(context.getString(R.string.action_cancel)).assertExists()
    }

    @Test
    fun simklPinDialogOpensWithDpadAndCancelRestoresRowFocus() {
        val owner = SimklAuthScope(1, 7)
        val canceled = mutableListOf<SimklAuthScope?>()
        setOverview(
            simklState = SimklSettingsUiState(
                mode = SimklConnectionMode.AWAITING_APPROVAL,
                userCode = "ABCDE",
                verificationUri = "https://simkl.com/pin",
                owner = owner
            ),
            simklActions = SimklDialogActions(onCancel = { canceled += it })
        )

        openSimklDialog()
        composeRule.onNodeWithText("ABCDE").assertIsDisplayed()
        pressDialogButton(R.string.action_cancel)
        composeRule.onNodeWithText("ABCDE").assertDoesNotExist()
        assertSimklRowFocus()
        composeRule.runOnIdle { assertEquals(listOf(owner), canceled) }
    }

    @Test
    fun simklDisconnectRequiresConfirmationAndRestoresRowFocus() {
        val owner = SimklAuthScope(1, 9)
        val disconnected = mutableListOf<SimklAuthScope>()
        setOverview(
            simklState = SimklSettingsUiState(
                mode = SimklConnectionMode.CONNECTED, username = "simkl-viewer", owner = owner
            ),
            simklActions = SimklDialogActions(onDisconnect = { disconnected += it })
        )

        openSimklDialog()
        composeRule.onNodeWithText(context.getString(R.string.simkl_sync_now)).assertIsDisplayed()
        pressDialogButton(R.string.trakt_disconnect)
        composeRule.onNodeWithText(context.getString(R.string.simkl_disconnect_title)).assertIsDisplayed()
        pressDialogButton(R.string.action_cancel)
        composeRule.onNodeWithText(context.getString(R.string.simkl_sync_now)).assertIsDisplayed()
        composeRule.runOnIdle { assertTrue(disconnected.isEmpty()) }

        pressDialogButton(R.string.trakt_disconnect)
        composeRule.onNodeWithText(context.getString(R.string.simkl_disconnect_title)).assertIsDisplayed()
        pressDialogButton(R.string.trakt_disconnect)
        composeRule.onNodeWithText(context.getString(R.string.simkl_disconnect_title)).assertDoesNotExist()
        assertSimklRowFocus()
        composeRule.runOnIdle { assertEquals(listOf(owner), disconnected) }
    }

    private fun openSimklDialog() {
        val row = composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
        row.performSemanticsAction(SemanticsActions.RequestFocus)
        row.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
    }

    private fun pressDialogButton(label: Int) {
        val button = composeRule.onNodeWithText(context.getString(label)).assertIsEnabled()
        button.performSemanticsAction(SemanticsActions.RequestFocus)
        button.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
    }

    private fun assertSimklRowFocus() {
        val row = composeRule.onNodeWithTag(TrackingSettingsTestTags.SIMKL_PROVIDER)
        composeRule.waitUntil { row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true }
        row.assertIsFocused()
    }

    private fun setOverview(
        traktState: TraktUiState = TraktUiState(),
        mdbListState: MdbListTrackerUiState = MdbListTrackerUiState(),
        trackingState: TrackingSettingsUiState = TrackingSettingsUiState(isReady = true),
        simklState: SimklSettingsUiState = SimklSettingsUiState(),
        simklActions: SimklDialogActions? = null,
        simklEnabled: Boolean = true
    ) {
        composeRule.setContent {
            NuvioTheme {
                TrackingSettingsOverview(
                    traktState = traktState,
                    mdbListState = mdbListState,
                    trackingState = trackingState,
                    simklState = simklState,
                    simklActions = simklActions,
                    simklEnabled = simklEnabled,
                    traktFocusRequester = remember { FocusRequester() },
                    mdbListFocusRequester = remember { FocusRequester() },
                    libraryFocusRequester = remember { FocusRequester() },
                    watchProgressFocusRequester = remember { FocusRequester() },
                    continueWatchingFocusRequester = remember { FocusRequester() },
                    moreLikeThisFocusRequester = remember { FocusRequester() },
                    onTraktClick = {},
                    onMdbListClick = {},
                    onLibrarySourceClick = {},
                    onWatchProgressClick = {},
                    onContinueWatchingWindowClick = {},
                    onMoreLikeThisClick = {},
                )
            }
        }
    }

    private fun scrollToTraktFeatures() {
        composeRule.onNodeWithTag(TrackingSettingsTestTags.OVERVIEW_LIST)
            .performScrollToIndex(2)
    }
}
