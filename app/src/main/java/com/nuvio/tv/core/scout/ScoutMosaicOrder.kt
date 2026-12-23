package com.nuvio.tv.core.scout

/** Only existing curated themes can be referenced. No graph edges, recursive collections or new art. */
internal object ScoutMosaicOrder {
    private val valid get() = ScoutSlices.all.mapTo(hashSetOf()) { it.id }

    fun effective(saved: List<String>?): List<String> =
        saved?.filter { it in valid }?.distinct() ?: ScoutSlices.homeTiles

    fun accepted(ids: List<String>): Boolean =
        ids.size <= valid.size && ids.size == ids.distinct().size && ids.all { it in valid }

    fun toggle(ids: List<String>, id: String): List<String> =
        if (id !in valid) ids else if (id in ids) ids - id else ids + id

    fun earlier(ids: List<String>, id: String): List<String> {
        val index = ids.indexOf(id)
        if (index <= 0) return ids
        return ids.toMutableList().apply { java.util.Collections.swap(this, index, index - 1) }
    }
}

internal data class ScoutMosaicDraft(val owner: ScoutSelection, val baseline: List<String>?, val ids: List<String>)

internal fun scoutMosaicDraft(owner: ScoutSelection, saved: List<String>?) =
    ScoutMosaicDraft(owner, saved?.toList(), ScoutMosaicOrder.effective(saved))
