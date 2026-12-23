package com.nuvio.tv.domain.model

/** A fixed thematic hero only if supplied. Otherwise reuse the focused title's artwork. */
internal object SignatureArtworkPolicy {
    /** Null means use the focused title, including when fixed artwork is absent. */
    fun fixedBackdrop(dynamic: Boolean, folder: String?, collection: String?): String? =
        if (dynamic) null else choose(folder, collection, null)

    fun choose(folder: String?, collection: String?, focused: String?): String? =
        listOf(folder, collection, focused).firstOrNull { !it.isNullOrBlank() }
}
