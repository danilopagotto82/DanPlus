package com.nuvio.tv.core.scout

/** General family suitability only; the profile's stricter rating gate still applies. */
internal object ScoutFamilyOccasionPolicy {
    private val familyRatings = mapOf(
        "US" to setOf("TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG"),
        "AU" to setOf("P", "C", "G", "PG"),
        "GB" to setOf("U", "PG"),
        "DE" to setOf("0", "6"),
        "NL" to setOf("AL", "6", "9"),
        "IE" to setOf("G", "PG"),
        "BR" to setOf("L", "LIVRE", "10")
    )

    fun allows(ratings: Map<String, String>): Boolean {
        val known = ratings.filterKeys { it in familyRatings }
        return known.isNotEmpty() && known.all { (country, rating) ->
            familyRatings.getValue(country).contains(rating.trim().uppercase(java.util.Locale.ROOT))
        }
    }
}
