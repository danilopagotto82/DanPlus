package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.Stream

internal fun groupStreamsByProvider(streams: List<Stream>): List<Stream> =
    streams.groupBy { it.addonName }.values.flatMap { addonStreams ->
        addonStreams.groupBy { it.normalizedProviderName() ?: it.addonName }
            .entries.sortedBy { it.key.lowercase() }
            .flatMap { it.value }
    }

private fun Stream.normalizedProviderName(): String? =
    pluginSourceName?.trim()?.takeIf(String::isNotBlank)

internal fun streamProviderHeader(stream: Stream, previous: Stream? = null): String? =
    stream.normalizedProviderName()?.takeIf {
        it != stream.addonName &&
            (previous?.addonName != stream.addonName || previous.normalizedProviderName() != it)
    }
