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

internal fun MutablePreferences.replacePart(spec: BackupStoreSpec, part: BackupPart, values: Map<String, BackupValue>) {
    asMap().keys.filter {
        // Older backups did not carry the Cinema opt-in. Preserve it if absent.
        val legacyCinemaOptIn = spec.name == com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE && it.name in setOf("enabled", "selection_mode")
        BackupCatalog.partFor(spec, it.name) == part && it.name !in values && !legacyCinemaOptIn
    }.forEach { remove(it) }
    values.forEach { (key, value) ->
        if (BackupCatalog.partFor(spec, key) != part) return@forEach
        putBackupValue(key, value)
    }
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
