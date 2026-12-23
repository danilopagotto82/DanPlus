package com.nuvio.tv.core.backup

import org.junit.Assert.*
import org.junit.Test

class ProfileVisualPayloadValidationTest {
    @Test fun malformedFusionNotCopied() {
        assertFalse(ProfileVisualPayloadValidation.valid(mapOf("stream_badge_rules" to BackupValue.Text("invalid"))))
        assertFalse(ProfileVisualPayloadValidation.valid(mapOf("stream_badge_rules" to BackupValue.Text("{}"))))
        val fixture = """{"imports":[{"sourceUrl":"https://example.com/fusion","filters":[{"name":"HD","pattern":"1080p"}]}]}"""
        assertTrue(ProfileVisualPayloadValidation.valid(mapOf("stream_badge_rules" to BackupValue.Text(fixture))))
    }
    @Test fun posterRequiresResolvableWebUrl() {
        assertTrue(ProfileVisualPayloadValidation.valid(mapOf("custom_poster_url_pattern" to BackupValue.Text("https://example.com/{imdb_id}.jpg"))))
        assertFalse(ProfileVisualPayloadValidation.valid(mapOf("custom_poster_url_pattern" to BackupValue.Text("https://example.com/{imdbId}.jpg"))))
        assertFalse(ProfileVisualPayloadValidation.valid(mapOf("custom_poster_url_pattern" to BackupValue.Text("file:///private/{imdb_id}.jpg"))))
        assertFalse(ProfileVisualPayloadValidation.valid(mapOf("custom_poster_url_pattern" to BackupValue.Text("not a URL"))))
    }
}
