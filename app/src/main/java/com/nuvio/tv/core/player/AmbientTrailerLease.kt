package com.nuvio.tv.core.player

/** Main-thread owner transitions, volatile read for the existing asynchronous preload path. */
internal class AmbientTrailerLease {
    private data class Ticket(val owner: Any, val revision: Long)
    @Volatile private var ticket: Ticket? = null

    val isHeld: Boolean get() = ticket != null

    fun reserve(owner: Any, revision: Long, poolIdle: Boolean): Boolean {
        if (!poolIdle) return false
        val current = ticket
        if (current != null) return current.owner === owner && current.revision == revision
        ticket = Ticket(owner, revision)
        return true
    }

    fun permits(owner: Any, revision: Long, ambient: Boolean): Boolean {
        val current = ticket
        return if (ambient) current != null && current.owner === owner && current.revision == revision
        else current == null
    }

    fun belongsTo(owner: Any): Boolean = ticket?.owner === owner
    fun isStale(revision: Long): Boolean = ticket?.let { it.revision != revision } == true
    fun revoke() { ticket = null }
}
