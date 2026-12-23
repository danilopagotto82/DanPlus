package com.nuvio.tv.ui.screens.search

enum class SearchSource { ADDONS, TMDB, BOTH }

sealed interface SearchEvent {
    data class QueryChanged(val query: String) : SearchEvent
    data object SubmitSearch : SearchEvent
    /** Moving from the text input to the results confirms the current search (see #2928 review). */
    data object RememberSearchFromTextInput : SearchEvent
    data object ClearRecentSearches : SearchEvent
    data class RemoveRecentSearch(val query: String) : SearchEvent

    data class LoadMoreCatalog(
        val catalogId: String,
        val addonId: String,
        val type: String
    ) : SearchEvent

    data class SelectDiscoverType(val type: String) : SearchEvent
    data class SelectDiscoverCatalog(val catalogKey: String) : SearchEvent
    data class SelectDiscoverGenre(val genre: String?) : SearchEvent
    data class SelectDiscoverLetter(val letter: String?) : SearchEvent
    data class SetDiscoverWatchFilter(val filter: DiscoverWatchFilter) : SearchEvent
    data class SetDiscoverYear(val year: Int?) : SearchEvent
    data object LoadNextDiscoverResults : SearchEvent

    data class SelectNativeScope(val scope: NativeSearchScope) : SearchEvent
    data class SelectSource(val source: SearchSource) : SearchEvent
    data object ReverseSourceOrder : SearchEvent
    data class SetSearchAddonsEnabled(val enabled: Boolean) : SearchEvent
    data object LoadNextNativePage : SearchEvent
    data object RetryNativeSearch : SearchEvent
    data class OpenNativeCollection(val hit: NativeSearchHit.Collection) : SearchEvent
    data object CloseNativeCollection : SearchEvent

    data object Retry : SearchEvent
}
