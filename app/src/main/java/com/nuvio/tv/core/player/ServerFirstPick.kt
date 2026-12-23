package com.nuvio.tv.core.player

import com.nuvio.tv.domain.model.Stream

/**
 * Auto-play's pick from the servers set to go first, in the order of the servers list: the viewer's own rule among
 * that server's copies, else its first copy only in legacy mode. A restricted session never turns a rejection into a pick.
 */
fun serverFirstPick(
    streams: List<Stream>,
    firstNames: Set<String>,
    requireSelection: Boolean = false,
    select: (List<Stream>) -> Stream?
): Stream? {
    for (name in firstNames) {
        val own = streams.filter { it.addonName == name }
        if (own.isEmpty()) continue
        select(own)?.let { return it }
        if (!requireSelection) return own.first()
    }
    return null
}
