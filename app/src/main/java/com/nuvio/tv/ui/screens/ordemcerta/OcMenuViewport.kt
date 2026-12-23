package com.nuvio.tv.ui.screens.ordemcerta

/** Budget the real first shelf rather than a fixed reserve independent of card scale. */
internal fun ocMenuHeroHeight(
    viewport: Float, searchHeight: Float, cardWidth: Float, fontScale: Float
): Float {
    val available = viewport.coerceAtLeast(0f)
    val cardHeight = cardWidth.coerceAtLeast(0f) / 1.77f
    // Both section/shelf headings, inter-row spacing, bottom breathing room and next label.
    val shelfChrome = 164f * fontScale.coerceIn(1f, 1.5f)
    val reserve = searchHeight.coerceAtLeast(0f) + cardHeight + shelfChrome
    // Very short displays retain a usable hero; remaining shelves stay vertically scrollable.
    val minimumHero = minOf(180f, available * .35f)
    return minOf(available * .43f, (available - reserve).coerceAtLeast(minimumHero))
}

internal fun ocUniverseHeroHeight(viewport: Float, fontScale: Float): Float {
    val available = viewport.coerceAtLeast(0f)
    val reserve = 350f / (16f / 9f) + 118f * fontScale.coerceIn(1f, 1.5f)
    return minOf(available * .48f, (available - reserve).coerceAtLeast(minOf(180f, available * .35f)))
}
