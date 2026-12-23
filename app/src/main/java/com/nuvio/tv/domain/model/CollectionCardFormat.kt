package com.nuvio.tv.domain.model

/** Applies only inside a collection. NATIVE preserves each title's own aspect ratio. */
enum class CollectionCardFormat {
    INHERIT, NATIVE, LANDSCAPE, PORTRAIT;

    fun resolveLandscape(global: Boolean): Boolean = when (this) {
        INHERIT -> global
        NATIVE, PORTRAIT -> false
        LANDSCAPE -> true
    }

    /** Only the portrait override changes native shape; landscape uses the existing renderer. */
    fun presentationShape(native: PosterShape): PosterShape =
        if (this == PORTRAIT) PosterShape.POSTER else native

    companion object {
        fun fromStored(value: String?): CollectionCardFormat =
            entries.firstOrNull { it.name == value } ?: INHERIT
    }
}
