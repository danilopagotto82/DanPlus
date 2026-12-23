package com.nuvio.tv.core.backup

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey

internal fun Preferences.toBackupValues(): Map<String, BackupValue> =
    asMap().mapNotNull { (key, raw) -> BackupValue.of(raw)?.let { key.name to it } }.toMap()

/** Older manual files remain readable, but only portable intentions may be written. */
internal fun portableCinemaValues(values: Map<String, BackupValue>): Map<String, BackupValue> =
    values.filterKeys { it == "enabled" || it == "language" }

internal fun MutablePreferences.replacePart(spec: BackupStoreSpec, part: BackupPart, values: Map<String, BackupValue>) {
    if (spec.kind == BackupStoreKind.PROFILE_STORE && spec.name == com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE) {
        if (part == BackupPart.SETTINGS) portableCinemaValues(values).forEach { (key, value) -> putBackupValue(key, value) }
        return
    }
    val collections = spec.kind == BackupStoreKind.PROFILE_STORE && spec.name == "collections" && part == BackupPart.SETTINGS
    val collectionKey = stringPreferencesKey("collections_json")
    val previousCollections = if (collections) this[collectionKey] else null
    if (collections) {
        requireCollectionBackupCompatible(toBackupValues()["collections_json"], values["collections_json"])
    }
    asMap().keys.filter {
        BackupCatalog.partFor(spec, it.name) == part && it.name !in values
    }.forEach { remove(it) }
    values.forEach { (key, value) ->
        if (BackupCatalog.partFor(spec, key) != part) return@forEach
        putBackupValue(key, value)
    }
    if (collections && previousCollections != this[collectionKey]) com.nuvio.tv.data.local.CollectionLocalVersioning.advance(this)
}

internal fun MutablePreferences.putBackupValue(key: String, value: BackupValue) {
    when (value) {
        is BackupValue.Text -> this[stringPreferencesKey(key)] = value.value
        is BackupValue.Flag -> this[booleanPreferencesKey(key)] = value.value
        is BackupValue.Whole -> this[intPreferencesKey(key)] = value.value
        is BackupValue.Big -> this[longPreferencesKey(key)] = value.value
        is BackupValue.Real -> this[floatPreferencesKey(key)] = value.value
        is BackupValue.Precise -> this[doublePreferencesKey(key)] = value.value
        is BackupValue.Texts -> this[stringSetPreferencesKey(key)] = value.value
    }
}
