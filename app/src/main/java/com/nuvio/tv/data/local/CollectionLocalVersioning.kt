package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/** Local-only metadata. It must not be copied to another installation or exported in backup. */
internal object CollectionLocalVersioning {
    val revisionKey = longPreferencesKey("collection_local_revision")
    val undoToken = stringPreferencesKey("collection_local_undo_token")
    val undoOwner = stringPreferencesKey("collection_local_undo_owner")
    val undoBefore = stringPreferencesKey("collection_local_undo_before")
    val undoBeforeDigest = stringPreferencesKey("collection_local_undo_before_digest")
    val undoAfterDigest = stringPreferencesKey("collection_local_undo_after_digest")
    val undoRevision = longPreferencesKey("collection_local_undo_revision")
    val keyNames = setOf(revisionKey.name, undoToken.name, undoOwner.name, undoBefore.name,
        undoBeforeDigest.name, undoAfterDigest.name, undoRevision.name)

    fun revision(prefs: Preferences): Long = (prefs[revisionKey] ?: 0L).also { require(it >= 0) }

    fun advance(prefs: MutablePreferences): Long {
        val current = revision(prefs)
        check(current < Long.MAX_VALUE) { "Collection revision exhausted" }
        val next = current + 1
        prefs[revisionKey] = next
        prefs.remove(undoToken)
        prefs.remove(undoOwner)
        prefs.remove(undoBefore)
        prefs.remove(undoBeforeDigest)
        prefs.remove(undoAfterDigest)
        prefs.remove(undoRevision)
        return next
    }
}
