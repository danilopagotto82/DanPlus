package com.nuvio.tv.core.scout.ask

/** No model inference, discovery for inference, custom host, or body at the zero-token gate. */
internal object AskEgressPolicy {
    const val MAX_ECONOMIC_PROVIDERS = 3

    // Candidates for a future verified free quota; a freeTier hint is never spending authority.
    fun economicCandidates(registered: Set<AskProvider>, active: AskProvider?): List<AskProvider> =
        (listOfNotNull(active) + AskProvider.entries).distinct()
            .filter { it in registered && it.freeTier && it != AskProvider.OTHER }
            .take(MAX_ECONOMIC_PROVIDERS)

    fun allows(request: AskHttpRequest): Boolean {
        if (!request.credentialValidation || request.body != null) return false
        val provider = AskProvider.entries.firstOrNull {
            it != AskProvider.OTHER && request.url == it.baseUrl + "/models"
        } ?: return false
        val expected = when (provider.format) {
            AskFormat.OPENAI -> setOf("Authorization")
            AskFormat.CLAUDE -> setOf("x-api-key", "anthropic-version")
            AskFormat.GEMINI -> setOf("x-goog-api-key")
        }
        return request.headers.keys == expected && request.headers.values.all {
            it.isNotBlank() && it.length <= 2048 && it.none(Char::isISOControl)
        }
    }
}
