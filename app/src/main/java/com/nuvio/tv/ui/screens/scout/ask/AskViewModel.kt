package com.nuvio.tv.ui.screens.scout.ask

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.nuvio.tv.BuildConfig
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.poster.patternForScreen
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.core.scout.ScoutArtwork
import com.nuvio.tv.core.scout.ScoutEngine
import com.nuvio.tv.core.scout.ask.AskPick
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.WatchedTitlesMode
import com.nuvio.tv.core.scout.ask.ASK_MAX_QUESTION
import com.nuvio.tv.core.scout.ask.ASK_MAX_SAVED_ROWS
import com.nuvio.tv.core.scout.ask.AskConfig
import com.nuvio.tv.core.scout.ask.AskFailure
import com.nuvio.tv.core.scout.ask.AskItem
import com.nuvio.tv.core.scout.ask.AskKeyTest
import com.nuvio.tv.core.scout.ask.AskKeyVault
import com.nuvio.tv.core.scout.ask.AskKeys
import com.nuvio.tv.core.scout.ask.AskOutcome
import com.nuvio.tv.core.scout.ask.AskPhonePairingSession
import com.nuvio.tv.core.scout.ask.AskProvider
import com.nuvio.tv.core.scout.ask.AskRowsStore
import com.nuvio.tv.core.scout.ask.AskRunner
import com.nuvio.tv.core.scout.ask.AskSavedRow
import com.nuvio.tv.core.scout.ask.AskService
import com.nuvio.tv.core.util.withAppLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.ratinglimit.RatingLimitGate
import com.nuvio.tv.core.scout.ask.AskLanPairingServer
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class AskStage { CHOOSE_AI, ASK, THINKING, RESULTS }

data class AskStarter(val text: String, val meta: MetaPreview? = null)

data class AskAsked(val question: String, val posters: List<String>, val rowId: String?)

data class AskUiState(
    val stage: AskStage = AskStage.ASK,
    val ownerValid: Boolean = true,
    val keys: AskKeys = AskKeys(),
    val selected: AskProvider = AskProvider.GEMINI,
    val testing: Boolean = false,
    val testMessage: String? = null,
    val testGood: Boolean = false,
    val phoneUrl: String? = null,
    val phoneQr: Bitmap? = null,
    val phoneError: String? = null,
    val phoneAutomatic: Boolean = false,
    val phoneRegistering: Boolean = false,
    val phoneReplyReady: Boolean = false,
    val question: String = "",
    val rowName: String = "",
    val results: List<AskItem> = emptyList(),
    val showSeen: Boolean = false,
    val dimWatched: Boolean = false,
    val failure: String? = null,
    val rowSaved: Boolean = false,
    val rowMessage: String? = null,
    val recent: List<String> = emptyList(),
    val savedRows: List<AskSavedRow> = emptyList(),
    val recentArt: Map<String, List<String>> = emptyMap(),
    val starters: List<AskStarter> = emptyList(),
    val wall: List<String> = emptyList(),
    val budgetDiagnostic: String? = null,
    val phonePrompt: String? = null
) {
    val items: List<AskItem>
        get() = if (showSeen) results else results.filterNot(AskItem::seen)

    val seenCount: Int
        get() = results.count(AskItem::seen)

    val asked: List<AskAsked>
        get() {
            val saved = savedRows.map { row ->
                AskAsked(row.question, row.items.mapNotNull { it.poster }.take(3), row.id)
            }
            val others = recent
                .filterNot { question -> savedRows.any { it.question.equals(question, ignoreCase = true) } }
                .map { AskAsked(it, recentArt[it].orEmpty(), null) }
            return saved + others
        }

    val providerName: String get() = (keys.active ?: selected).displayName()
    val economicCandidates: List<AskProvider> get() =
        com.nuvio.tv.core.scout.ask.AskEgressPolicy.economicCandidates(keys.configs.keys, keys.active)
}

internal fun AskProvider.displayName(): String = when (this) {
    AskProvider.GEMINI -> "Gemini"
    AskProvider.GROQ -> "Groq"
    AskProvider.CHATGPT -> "OpenAI"
    AskProvider.CLAUDE -> "Claude"
    AskProvider.OTHER -> "AI"
}

@HiltViewModel
class AskViewModel @Inject constructor(
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
    @ApplicationContext private val context: Context,
    private val service: AskService,
    private val vault: AskKeyVault,
    private val rows: AskRowsStore,
    private val runner: AskRunner,
    private val artwork: ScoutArtwork,
    private val layout: LayoutPreferenceDataStore,
    private val engine: dagger.Lazy<ScoutEngine>,
    private val authManager: AuthManager,
    private val ratingLimit: RatingLimitGate
) : ViewModel() {
    private val _state = MutableStateFlow(AskUiState(ownerValid = false))
    val state: StateFlow<AskUiState> = _state.asStateFlow()

    private val keyOwner = vault.captureOwner()
    private val startQuestion: String? = savedStateHandle.get<String>(ARG_QUESTION)
    val leavesWithBack: Boolean get() = startQuestion != null
    val phonePairingAvailable: Boolean get() = (BuildConfig.DANPLUS_ASK_LAN_PAIRING_LAB_ENABLED || BuildConfig.DANPLUS_ASK_LAN_PAIRING_PRIVATE_ENABLED)
    private var pairingWork: Job? = null
    private var pairingAccount: String? = null
    private var pendingPhoneReply: String? = null

    private fun autoAccountCurrent(account: String): Boolean =
        ownerCurrent() && keyOwner?.profileId == 1 && ratingLimit.limitFor(1) == null &&
            (account == "local" || (authManager.currentUserId == account && authManager.hasLiveSession()))

    private fun autoSessionCurrent(session: AskPhonePairingSession, account: String): Boolean =
        pairing === session && pairingAccount == account && autoAccountCurrent(account) &&
            _state.value.stage == AskStage.CHOOSE_AI && !_state.value.testing

    private fun promptSessionCurrent(session: AskPhonePairingSession): Boolean =
        pairing === session && ownerCurrent() && _state.value.stage == AskStage.ASK && !_state.value.testing

    private var pairing: AskPhonePairingSession? = null
    private var pairingExpiry: Job? = null
    private var askJob: Job? = null

    private fun ownerCurrent(): Boolean = keyOwner?.let(vault::ownerCurrent) == true
    private fun invalidateOwner() {
        askJob?.cancel()
        stopPhonePage()
        _state.value = AskUiState(ownerValid = false, stage = AskStage.CHOOSE_AI,
            testMessage = text(R.string.scout_ai_owner_changed))
    }

    init {
        viewModelScope.launch {
            authManager.authState.collect {
                pairingAccount?.let { if (!autoAccountCurrent(it)) stopPhonePage() }
            }
        }
        viewModelScope.launch {
            ratingLimit.limits.collect {
                pairingAccount?.let { if (!autoAccountCurrent(it)) stopPhonePage() }
            }
        }
        keyOwner?.let { captured ->
            viewModelScope.launch {
                vault.ownerChanges(captured).collect { current ->
                    if (!current) invalidateOwner()
                }
            }
        }
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) {
                keyOwner?.takeIf(vault::ownerCurrent)?.let { vault.current(it.profileId) } ?: AskKeys()
            }
            if (!ownerCurrent()) { invalidateOwner(); return@launch }
            _state.update {
                it.copy(
                    ownerValid = true,
                    keys = keys,
                    selected = keys.active ?: it.selected,
                    stage = if (keys.activeConfig == null) AskStage.CHOOSE_AI else AskStage.ASK
                )
            }
            val budget = service.budgetDiagnostic()
            if (!ownerCurrent()) { invalidateOwner(); return@launch }
            _state.update { it.copy(budgetDiagnostic = if (budget.ledgerAvailable)
                text(R.string.scout_ai_budget_local, budget.committedTokens ?: 0L)
                else text(R.string.scout_ai_budget_unavailable)) }
            if (keys.activeConfig != null) startQuestion?.let(::ask)
        }
        viewModelScope.launch { rows.recent.collect { list -> _state.update { it.copy(recent = list) } } }
        viewModelScope.launch { rows.recentArt.collect { art -> _state.update { it.copy(recentArt = art) } } }
        _state.update { it.copy(starters = starterTexts().map { text -> AskStarter(text) }) }
        viewModelScope.launch { loadArtwork() }
        viewModelScope.launch {
            layout.watchedTitlesMode.collect { mode -> _state.update { it.copy(dimWatched = mode != WatchedTitlesMode.SHOW) } }
        }
        viewModelScope.launch { rows.rows.collect { list -> _state.update { it.copy(savedRows = list) } } }
    }

    private fun text(id: Int, vararg args: Any): String = context.withAppLocale().getString(id, *args)

    private fun starterTexts(): List<String> = listOf(
        R.string.scout_question_example_1, R.string.scout_question_example_2,
        R.string.scout_question_example_3, R.string.scout_question_example_4
    ).map { unquoted(text(it)) }

    private suspend fun loadArtwork() {
        val show = { art: List<MetaPreview?> ->
            _state.update { current ->
                current.copy(starters = current.starters.mapIndexed { index, starter -> starter.copy(meta = art.getOrNull(index) ?: starter.meta) })
            }
        }
        val art = withContext(Dispatchers.IO) { runCatching { service.titleArt(STARTER_TITLES, onFound = { show(it) }) }.getOrNull() }.orEmpty()
        if (art.isNotEmpty()) show(art)
        val own = withContext(Dispatchers.IO) {
            runCatching {
                val pattern = patternForScreen(
                    layout.customPosterUrlPattern.first(),
                    CustomPosterScreen.SEARCH,
                    layout.customPosterEnabledScreens.first()
                )
                artwork.withPattern(
                    engine.get().activePool()?.picked.orEmpty().take(WALL_POSTERS).mapNotNull { pick ->
                        pick.poster?.let { poster ->
                            MetaPreview(
                                id = "tmdb:${pick.tmdbId}",
                                type = if (pick.tv) ContentType.SERIES else ContentType.MOVIE,
                                rawType = if (pick.tv) "series" else "movie",
                                name = pick.name,
                                poster = poster,
                                posterShape = PosterShape.POSTER,
                                background = null,
                                logo = null,
                                description = null,
                                releaseInfo = null,
                                imdbRating = null,
                                genres = emptyList()
                            )
                        }
                    },
                    pattern
                ).mapNotNull { it.poster }
            }.getOrNull()
        }.orEmpty()
        _state.update { current ->
            current.copy(
                wall = (own + current.asked.flatMap { it.posters } + art.filterNotNull().mapNotNull { it.poster })
                    .distinct()
                    .take(WALL_POSTERS)
            )
        }
    }

    fun consumePhonePrompt() = _state.update { it.copy(phonePrompt = null) }

    fun startPhonePage() {
        stopPhonePage()
        val current = _state.value
        val owner = keyOwner?.takeIf(vault::ownerCurrent) ?: run { invalidateOwner(); return }
        if (current.testing || current.selected == AskProvider.OTHER) return
        val account = authManager.currentUserId ?: "local"
        if (!phonePairingAvailable || !autoAccountCurrent(account)) {
            _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_auto_unavailable)) }
            return
        }
        val now = SystemClock.elapsedRealtime()
        val session = AskPhonePairingSession.issue(owner, current.selected, now) ?: return
        pairing = session
        pairingAccount = account
        _state.update { it.copy(phoneAutomatic = true, phoneRegistering = true) }
        pairingExpiry = viewModelScope.launch {
            delay(AskPhonePairingSession.TTL_MS)
            if (pairing === session) {
                stopPhonePage()
                _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_expired)) }
            }
        }
        pairingWork = viewModelScope.launch {
            val offer = session.offer(owner, SystemClock.elapsedRealtime())
            var server: AskLanPairingServer? = null
            fun fail() {
                if (pairing === session) {
                    stopPhonePage()
                    _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_auto_unavailable)) }
                }
            }
            try {
                if (offer == null) { fail(); return@launch }
                // Assign in IO before returning so cancellation cannot lose an opened listener.
                withContext(Dispatchers.IO) {
                    server = AskLanPairingServer.startLocal(context, offer, now + AskPhonePairingSession.TTL_MS)
                }
                val local = server ?: run { fail(); return@launch }
                if (!autoSessionCurrent(session, account)) { fail(); return@launch }
                val qr = try { local.qr(offer)?.let { QrCodeGenerator.generate(it) } }
                    catch (_: Exception) { null }
                    finally { offer.keyMaterial.fill(0) }
                if (qr == null) { fail(); return@launch }
                _state.update { it.copy(phoneQr = qr, phoneRegistering = false) }
                while (autoSessionCurrent(session, account)) {
                    val prompt = local.takePrompt()
                    if (!autoSessionCurrent(session, account)) { fail(); return@launch }
                    if (prompt != null) {
                        _state.update { it.copy(phonePrompt = prompt) }
                        ask(prompt)
                    }
                    val reply = local.take()
                    if (!autoSessionCurrent(session, account)) { fail(); return@launch }
                    if (reply != null) {
                        pendingPhoneReply = reply
                        _state.update { it.copy(phoneQr = null, phoneReplyReady = true) }
                        // Allow the phone's HTTP response to complete; submit is already consumed.
                        while (autoSessionCurrent(session, account) && _state.value.phoneReplyReady) delay(250)
                        return@launch
                    }
                    if (!local.isAlive) { fail(); return@launch }
                    delay(250)
                }
                fail()
            } finally {
                offer?.keyMaterial?.fill(0)
                withContext(NonCancellable + Dispatchers.IO) { server?.closeLocal() }
            }
        }
    }

    fun approveAutomaticPhoneReply() {
        val reply = pendingPhoneReply ?: return
        if (_state.value.phoneAutomatic && _state.value.phoneReplyReady) approvePhoneReply(reply)
    }

    fun startPromptPhonePage() {
        stopPhonePage()
        val current = _state.value
        val owner = keyOwner?.takeIf(vault::ownerCurrent) ?: run { invalidateOwner(); return }
        if (current.testing || current.stage != AskStage.ASK) return
        if (!phonePairingAvailable) {
            _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_auto_unavailable)) }
            return
        }
        val provider = current.keys.active ?: current.selected.takeIf { it != AskProvider.OTHER } ?: AskProvider.GEMINI
        val now = SystemClock.elapsedRealtime()
        val session = AskPhonePairingSession.issue(owner, provider, now) ?: return
        pairing = session
        pairingAccount = "prompt"
        _state.update { it.copy(phoneAutomatic = true, phoneRegistering = true, phoneError = null) }
        pairingExpiry = viewModelScope.launch {
            delay(AskPhonePairingSession.TTL_MS)
            if (pairing === session) {
                stopPhonePage()
                _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_expired)) }
            }
        }
        pairingWork = viewModelScope.launch {
            val offer = session.offer(owner, SystemClock.elapsedRealtime())
            var server: AskLanPairingServer? = null
            fun fail() {
                if (pairing === session) {
                    stopPhonePage()
                    _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_auto_unavailable)) }
                }
            }
            try {
                if (offer == null) { fail(); return@launch }
                withContext(Dispatchers.IO) {
                    server = AskLanPairingServer.startLocal(context, offer, now + AskPhonePairingSession.TTL_MS)
                }
                val local = server ?: run { fail(); return@launch }
                if (!promptSessionCurrent(session)) { fail(); return@launch }
                val qr = try { local.promptQr(offer)?.let { QrCodeGenerator.generate(it) } }
                    catch (_: Exception) { null }
                    finally { offer.keyMaterial.fill(0) }
                if (qr == null) { fail(); return@launch }
                _state.update { it.copy(phoneQr = qr, phoneRegistering = false, phoneError = null) }
                while (promptSessionCurrent(session)) {
                    val prompt = local.takePrompt()
                    if (!promptSessionCurrent(session)) { fail(); return@launch }
                    if (prompt != null) {
                        _state.update { it.copy(phonePrompt = prompt) }
                        return@launch
                    }
                    if (!local.isAlive) { fail(); return@launch }
                    delay(250)
                }
                fail()
            } finally {
                offer?.keyMaterial?.fill(0)
                withContext(NonCancellable + Dispatchers.IO) { server?.closeLocal() }
            }
        }
    }

    fun stopPhonePage() {
        pairingWork?.cancel()
        pairingWork = null
        pairingAccount = null
        pendingPhoneReply = null
        pairingExpiry?.cancel()
        pairingExpiry = null
        pairing?.revoke()
        pairing = null
        _state.update { it.copy(phoneUrl = null, phoneQr = null, phoneError = null, phoneAutomatic = false, phoneRegistering = false, phoneReplyReady = false) }
    }

    /** Explicit TV confirmation; no provider request, no remote save. Reuse owner-checked local vault. */
    fun approvePhoneReply(reply: String) {
        val owner = keyOwner?.takeIf(vault::ownerCurrent) ?: run { invalidateOwner(); return }
        val state = _state.value
        val session = pairing ?: return
        if (state.stage != AskStage.CHOOSE_AI || state.testing) { stopPhonePage(); return }
        if (state.phoneAutomatic && (pairingAccount?.let { autoSessionCurrent(session, it) } != true ||
                pendingPhoneReply != reply || !state.phoneReplyReady)) {
            stopPhonePage()
            return
        }
        val candidate = session.acceptReply(owner, SystemClock.elapsedRealtime(), true, reply.trim())
        stopPhonePage()
        if (candidate == null || candidate.provider != state.selected || !vault.ownerCurrent(owner)) {
            _state.update { it.copy(phoneError = text(R.string.scout_ai_pairing_invalid)) }
            return
        }
        saveLocalKey(candidate.key)
    }

    fun saveLocalKey(raw: String) {
        val owner = keyOwner?.takeIf(vault::ownerCurrent) ?: run { invalidateOwner(); return }
        val provider = _state.value.selected
        val key = raw.trim()
        if (_state.value.testing || provider == AskProvider.OTHER || key.isEmpty()) return
        val savedConfig = AskConfig(provider, key)
        _state.update { it.copy(testing = true, testMessage = null, testGood = false) }
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) {
                runCatching {
                    if (vault.save(owner, savedConfig)) vault.current(owner.profileId) else null
                }.getOrNull()
            }
            if (!vault.ownerCurrent(owner)) { invalidateOwner(); return@launch }
            if (keys != null) {
                _state.update {
                    it.copy(
                        keys = keys,
                        selected = provider,
                        testMessage = text(R.string.scout_ai_key_saved_local),
                        testGood = false
                    )
                }
                // ARC flow (ysosrs123/NuvioTV-Fork @ 0a1a5770): auto-test saved key and show real result on TV.
                runTest(savedConfig, advanceWhenGood = true)
            } else {
                _state.update {
                    it.copy(
                        testing = false,
                        testMessage = text(R.string.scout_ai_owner_changed),
                        testGood = false
                    )
                }
            }
        }
    }

    fun lookAtProvider(provider: AskProvider) {
        if (_state.value.testing) return
        if (provider != _state.value.selected) {
            stopPhonePage()
            _state.update { it.copy(selected = provider, testMessage = null, testGood = false) }
        }
    }

    fun selectProvider(provider: AskProvider) {
        if (!ownerCurrent() || _state.value.testing) return
        if (provider != _state.value.selected) stopPhonePage()
        val hasKey = provider in _state.value.keys.configs
        _state.update { it.copy(selected = provider, testMessage = null, testGood = false) }
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) {
                val owner = keyOwner ?: return@withContext null
                runCatching {
                    if (hasKey && vault.select(owner, provider) && vault.ownerCurrent(owner)) vault.current(owner.profileId) else null
                }.getOrNull()
            } ?: return@launch
            if (!ownerCurrent()) { invalidateOwner(); return@launch }
            _state.update { it.copy(keys = keys) }
        }
    }

    fun testSelected() {
        if (!ownerCurrent()) { invalidateOwner(); return }
        if (_state.value.testing) return
        val config = _state.value.keys.configs[_state.value.selected] ?: return
        stopPhonePage()
        runTest(config, advanceWhenGood = false)
    }

    fun removeSelectedKey() {
        if (!ownerCurrent() || _state.value.testing) return
        stopPhonePage()
        val provider = _state.value.selected
        viewModelScope.launch {
            val keys = withContext(Dispatchers.IO) {
                val owner = keyOwner ?: return@withContext null
                runCatching {
                    if (vault.remove(owner, provider) && vault.ownerCurrent(owner)) vault.current(owner.profileId) else null
                }.getOrNull()
            } ?: return@launch
            if (!ownerCurrent()) { invalidateOwner(); return@launch }
            _state.update { it.copy(keys = keys, selected = keys.active ?: it.selected, testMessage = null, testGood = false) }
        }
    }

    private fun runTest(config: AskConfig, advanceWhenGood: Boolean) {
        _state.update { it.copy(testing = true) }
        viewModelScope.launch {
            val result = service.testKey(config)
            if (!ownerCurrent()) { invalidateOwner(); return@launch }
            val good = result is AskKeyTest.Good
            val message = when (result) {
                AskKeyTest.Good -> text(R.string.scout_ai_test_good)
                is AskKeyTest.Failed -> text(failureText(result.failure))
            }
            _state.update {
                it.copy(
                    testing = false,
                    testMessage = message,
                    testGood = good,
                    stage = if (good && advanceWhenGood && it.stage == AskStage.CHOOSE_AI) AskStage.ASK else it.stage
                )
            }
        }
    }

    fun openChooseAi() = _state.update { it.copy(stage = AskStage.CHOOSE_AI) }
    fun backToAsk() {
        stopPhonePage()
        _state.update { it.copy(stage = AskStage.ASK, failure = null) }
    }

    fun cancelAsk() {
        askJob?.cancel()
        _state.update { it.copy(stage = AskStage.ASK) }
    }

    fun ask(rawQuestion: String) {
        if (!ownerCurrent()) { invalidateOwner(); return }
        val question = rawQuestion.trim().take(ASK_MAX_QUESTION)
        if (question.isEmpty()) return
        askJob?.cancel()
        _state.update {
            it.copy(stage = AskStage.THINKING, question = question, failure = null, results = emptyList(), showSeen = false, rowSaved = false, rowMessage = null)
        }
        askJob = viewModelScope.launch {
            when (val outcome = runner.ask(question)) {
                is AskOutcome.Answer -> {
                    _state.update {
                        it.copy(
                            stage = AskStage.RESULTS,
                            rowName = outcome.rowName,
                            results = outcome.items + outcome.held,
                            showSeen = outcome.items.isEmpty() || outcome.items.any(AskItem::seen)
                        )
                    }
                }
                is AskOutcome.Failed -> _state.update {
                    it.copy(
                        stage = if (outcome.failure == AskFailure.NO_KEY) AskStage.CHOOSE_AI else AskStage.ASK,
                        failure = text(failureText(outcome.failure))
                    )
                }
            }
        }
    }

    fun toggleSeen() = _state.update { it.copy(showSeen = !it.showSeen) }

    fun saveRow() {
        if (!ownerCurrent()) { invalidateOwner(); return }
        val state = _state.value
        viewModelScope.launch {
            val saved = rows.save(state.question, state.rowName, state.items)
            _state.update {
                it.copy(
                    rowSaved = saved,
                    rowMessage = if (saved) text(R.string.scout_question_saved_note)
                    else text(R.string.scout_question_rows_full, ASK_MAX_SAVED_ROWS)
                )
            }
        }
    }

    fun clearAsked() {
        viewModelScope.launch { rows.clearRecent() }
    }

    fun forgetAsked(question: String) {
        viewModelScope.launch { rows.forgetRecent(question) }
    }

    fun removeRow(id: String) {
        viewModelScope.launch { rows.removeRow(id) }
    }

    override fun onCleared() {
        stopPhonePage()
        super.onCleared()
    }
}

internal const val ARG_QUESTION = "q"
private const val WALL_POSTERS = 16
private val STARTER_TITLES = listOf(
    AskPick("Interstellar", 2014, false, ""),
    AskPick("Dark", 2017, true, ""),
    AskPick("Frozen Planet", 2011, true, ""),
    AskPick("Severance", 2022, true, "")
)

internal fun unquoted(text: String): String =
    text.trim().trim('"', '\u201C', '\u201D', '\u201E', '\u00AB', '\u00BB', '\u300C', '\u300D', '\u2018', '\u2019', ' ')

internal fun failureText(failure: AskFailure): Int = when (failure) {
    AskFailure.NO_KEY -> R.string.scout_question_error_no_key
    AskFailure.BAD_KEY -> R.string.scout_question_error_bad_key
    AskFailure.NO_CREDIT -> R.string.scout_question_error_no_credit
    AskFailure.BUDGET_BLOCKED -> R.string.scout_ai_budget_blocked
    AskFailure.RATE_LIMITED -> R.string.scout_question_error_rate
    AskFailure.MODEL_GONE -> R.string.scout_question_error_model
    AskFailure.REGION -> R.string.scout_question_error_region
    AskFailure.DECLINED -> R.string.scout_question_error_declined
    AskFailure.CUT_OFF -> R.string.scout_question_error_cut
    AskFailure.BUSY -> R.string.scout_question_error_busy
    AskFailure.NETWORK -> R.string.scout_question_error_network
    AskFailure.BAD_ANSWER -> R.string.scout_question_error_answer
    AskFailure.NOTHING_FOUND -> R.string.scout_question_error_nothing
    AskFailure.REJECTED -> R.string.scout_question_error_rejected
}
