package com.nuvio.tv.ui.screens.ambient

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.data.local.AmbientModeDataStore
import com.nuvio.tv.domain.model.AmbientModeSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val PRELOAD_DELAY_MS = 20_000L
private const val REFRESH_INTERVAL_MS = 30L * 60_000L

@HiltViewModel
class AmbientModeViewModel @Inject constructor(
    dataStore: AmbientModeDataStore,
    private val loader: AmbientSlideLoader,
    private val profiles: com.nuvio.tv.core.profile.ProfileManager,
    private val ratings: com.nuvio.tv.core.ratinglimit.RatingLimitGate,
    private val trailerService: com.nuvio.tv.data.trailer.TrailerService,
    private val tmdbService: com.nuvio.tv.core.tmdb.TmdbService
) : ViewModel() {

    val settings: StateFlow<AmbientModeSettings> = dataStore.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, AmbientModeSettings())

    private val _slides = MutableStateFlow<List<AmbientSlide>>(emptyList())
    val slides: StateFlow<List<AmbientSlide>> = _slides.asStateFlow()

    private var loadJob: Job? = null
    private var loadingKeys: List<String>? = null
    private var loadedKeys: List<String>? = null
    private var loadedAt = 0L
    private var loadingRevision: Long? = null
    internal val profileRevision: StateFlow<Long> get() = profiles.profileSelectionRevision
    internal val activeProfileId: StateFlow<Int> get() = profiles.activeProfileId

    internal suspend fun trailerFor(slide: AmbientSlide): com.nuvio.tv.data.trailer.TrailerPlaybackSource? {
        val owner = profiles.activeProfileId.value
        val revision = profileRevision.value
        val id = slide.trailerId ?: return null
        val type = slide.trailerType ?: return null
        if (!settings.value.enabled || !settings.value.trailersEnabled || !profiles.activeProfileReady.value ||
            slide.profileId != owner || slide.profileRevision != revision || ratings.limitFor(owner) != null ||
            profiles.savedActiveProfileId() != owner) return null
        val result = try {
            kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                com.nuvio.tv.data.trailer.lookupTrailerPreview(
                    trailerService, tmdbService, id, type, slide.title, slide.trailerYear, slide.trailerImdbId, slide.trailerYtIds
                ).source
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (profiles.savedActiveProfileId() != owner) return null
        return result.takeIf {
            profiles.activeProfileReady.value && profiles.activeProfileId.value == owner &&
                profileRevision.value == revision && settings.value.enabled &&
                settings.value.trailersEnabled && ratings.limitFor(owner) == null
        }
    }

    init {
        viewModelScope.launch {
            settings
                .map { it.enabled to it.catalogKeys }
                .distinctUntilChanged()
                .collectLatest { (enabled, keys) ->
                    if (!enabled) {
                        loadJob?.cancel()
                        loadJob = null
                        loadingKeys = null
                        loadingRevision = null
                        loadedKeys = null
                        loadedAt = 0L
                        _slides.value = emptyList()
                        return@collectLatest
                    }
                    if (loadedKeys != keys) {
                        _slides.value = emptyList()
                        loadedAt = 0L
                    }
                    if (loadingKeys != keys) loadJob?.cancel()
                    delay(PRELOAD_DELAY_MS)
                    refresh(keys)
                }
        }
    }

    fun onShown() {
        if (!settings.value.enabled) return
        val keys = settings.value.catalogKeys
        val stale = SystemClock.elapsedRealtime() - loadedAt > REFRESH_INTERVAL_MS
        if (keys != loadedKeys || stale || _slides.value.none {
                it.profileId == profiles.activeProfileId.value && it.profileRevision == profileRevision.value
            }) {
            refresh(keys)
        } else {
            _slides.value = _slides.value.shuffled()
        }
    }

    private fun refresh(keys: List<String>) {
        if (!AmbientTrailerPolicy.acceptsCatalogResult(settings.value.enabled, keys, settings.value.catalogKeys)) return
        val revision = profileRevision.value
        if (loadJob?.isActive == true && loadingKeys == keys && loadingRevision == revision) return
        loadJob?.cancel()
        loadingKeys = keys
        loadingRevision = revision
        loadJob = viewModelScope.launch {
            val slides = try {
                loader.load(keys)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
            if (profileRevision.value != revision ||
                !AmbientTrailerPolicy.acceptsCatalogResult(settings.value.enabled, keys, settings.value.catalogKeys)) return@launch
            if (slides.isNotEmpty() || keys != loadedKeys || _slides.value.any { it.profileRevision != revision }) {
                _slides.value = slides
            }
            loadedKeys = keys
            loadedAt = SystemClock.elapsedRealtime()
        }
    }
}
