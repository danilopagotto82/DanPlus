package com.nuvio.tv.updater

import com.nuvio.tv.data.remote.dto.GitHubReleaseDto

internal object ReleaseSelector {
    private val codePattern = Regex("""<!-- nuvio-fork-version-code: ([1-9][0-9]*) -->""")

    fun versionCode(release: GitHubReleaseDto): Long? =
        codePattern.find(release.body.orEmpty())?.groupValues?.get(1)?.toLongOrNull()

    /** Installed notes must contain exactly one canonical marker for this build. Never show a newer build's notes. */
    internal fun installedNotes(markdown: String, installedCode: Int): String {
        if (installedCode <= 0 || markdown.length > 256_000) return ""
        val markers = Regex("(?i)<!--\\s*nuvio-fork-version-code\\s*:").findAll(markdown).count()
        val match = codePattern.findAll(markdown).singleOrNull() ?: return ""
        if (markers != 1 || match.groupValues[1].toLongOrNull() != installedCode.toLong()) return ""
        return markdown.removeRange(match.range).trim()
    }

    // GitHub prerelease flags never exclude releases from this fork's single stream.
    fun eligibleReleases(releases: List<GitHubReleaseDto>): List<GitHubReleaseDto> = releases
        .filter { !it.draft && VersionUtils.parse(it.tagName) != null }
        .sortedWith(compareByDescending<GitHubReleaseDto> { versionCode(it) ?: Long.MIN_VALUE }
            .thenByDescending { VersionUtils.parse(it.tagName) })
}
