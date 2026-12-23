package com.nuvio.tv.ui.screens.ordemcerta

/** The preview follows visible focus, never changes the saved main journey. */
internal fun ocJourneyPreviewId(visibleIds: List<String>, focusedId: String?, featuredId: String?): String? =
    focusedId?.takeIf { it in visibleIds } ?: featuredId?.takeIf { it in visibleIds } ?: visibleIds.firstOrNull()
