package com.nuvio.tv.ui.screens.cast

import com.nuvio.tv.domain.model.PersonDetail

/** DP-NOV-05: Quick filter tabs for the actor's filmography page. */
enum class CastCreditFilter {
    ALL,
    MOVIES,
    SERIES
}

sealed interface CastDetailUiState {
    data object Loading : CastDetailUiState
    data class Success(
        val personDetail: PersonDetail,
        val creditFilter: CastCreditFilter = CastCreditFilter.ALL
    ) : CastDetailUiState
    data class Error(val message: String) : CastDetailUiState
}
