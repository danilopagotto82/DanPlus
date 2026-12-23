package com.nuvio.tv.core.backup

import com.nuvio.tv.core.poster.CustomPosterUrlResolver
import com.nuvio.tv.core.streams.StreamBadgeRules
import kotlinx.serialization.json.Json
import java.net.URI

/** Local schema/URL checks only. Never fetch or log a private visual-service URL. */
internal object ProfileVisualPayloadValidation {
    private val json = Json { ignoreUnknownKeys = true }

    fun valid(values: Map<String, BackupValue>): Boolean = runCatching {
        val fusion = values["stream_badge_rules"]
        if (fusion != null) {
            val raw = (fusion as BackupValue.Text).value
            require(raw.length <= 2_000_000)
            require(json.decodeFromString(StreamBadgeRules.serializer(), raw).normalized().hasImport)
        }
        val poster = values["custom_poster_url_pattern"]
        if (poster != null) {
            val raw = (poster as BackupValue.Text).value
            require(raw.length <= 8192 && raw.none { it.isISOControl() })
            val ids = CustomPosterUrlResolver.ContentIds("tt1234567", "tt1234567", "42", "42",
                "42", "42", "42", "42")
            val resolved = requireNotNull(CustomPosterUrlResolver.resolve(raw, ids, "movie"))
            val uri = URI(resolved)
            require(uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrBlank())
        }
        true
    }.getOrDefault(false)
}
