package com.nuvio.tv.ui.screens.ambient

data class AmbientSlide(
    val id: String,
    val title: String,
    val backdropUrl: String,
    val logoUrl: String?,
    val genres: List<String>,
    val trailerId: String? = null,
    val trailerType: String? = null,
    val trailerYear: String? = null,
    val trailerImdbId: String? = null,
    val trailerYtIds: List<String> = emptyList(),
    val profileId: Int? = null,
    val profileRevision: Long? = null
)
