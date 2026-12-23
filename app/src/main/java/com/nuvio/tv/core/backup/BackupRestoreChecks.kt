package com.nuvio.tv.core.backup

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaQuality
import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

data class BackupApplyResult(val written: Int, val failed: Int)

internal object BackupRestoreChecks {
    fun validateOnline(entries: Map<BackupPart, List<BackupEntry>>) {
        validate(entries, entries.keys)
    }

    /** Throws before anything is written when an entry of the chosen [parts] could not be restored as saved. */
    fun validate(entries: Map<BackupPart, List<BackupEntry>>, parts: Set<BackupPart>) {
        val cinemaSlots = mutableSetOf<Int>()
        parts.forEach { part ->
            entries[part].orEmpty().forEach { entry ->
                val spec = BackupCatalog.spec(entry.kind, entry.store) ?: return@forEach
                when (entry.kind) {
                    BackupStoreKind.PROFILE_STORE -> requireProfile(entry)
                    BackupStoreKind.PROTECTED, BackupStoreKind.FILE -> {
                        if (entry.kind == BackupStoreKind.FILE) requireProfile(entry)
                        else if (!BackupCatalog.validProtectedSlot(spec, entry.profileId)) {
                            throw BackupFormatException("invalid credential slot for ${spec.name}")
                        }
                        if (entry.text == null) throw BackupFormatException("no text in ${spec.name}")
                    }
                    BackupStoreKind.BOX_STORE, BackupStoreKind.PREFS, BackupStoreKind.SECTION -> Unit
                }
                if (entry.isCinemaSettings) {
                    if (!cinemaSlots.add(checkNotNull(entry.profileId))) throw BackupFormatException("Duplicate Cinema profile")
                    validateCinema(spec, part, entry.values)
                }
                (entry.values["profiles_json"] as? BackupValue.Text)?.let { profiles ->
                    val parsed = runCatching { Json.parseToJsonElement(profiles.value) }.getOrNull()
                    if (parsed !is JsonArray) throw BackupFormatException("bad profiles")
                }
            }
        }
    }

    /** Used by the manual restorer after any selected local profile metadata has been written. */
    fun cinemaRestoreTargets(source: String?, destination: String?, signedIn: Boolean): Map<Int, Int> {
        if (!signedIn && source == null && destination == null) return mapOf(1 to 1)
        val sourceProfiles = cinemaProfiles(source)
        if (!signedIn) return if (source == destination) sourceProfiles.keys.associateWith { it } else emptyMap()

        val destinationSlots = cinemaProfiles(destination).entries.mapNotNull { (slot, stableId) ->
            stableId?.let { it to slot }
        }.toMap()
        return sourceProfiles.mapNotNull { (slot, stableId) ->
            stableId?.let { destinationSlots[it] }?.let { slot to it }
        }.toMap()
    }

    private fun cinemaProfiles(text: String?): Map<Int, String?> {
        if (text == null) return emptyMap()
        val profiles = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyMap()
        val slots = mutableMapOf<Int, String?>()
        val stableIds = mutableSetOf<String>()
        for (item in profiles) {
            val profile = item as? JsonObject ?: return emptyMap()
            val slot = (profile["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return emptyMap()
            val stableId = (profile["serverProfileId"] as? JsonPrimitive)?.takeIf { it.isString }
                ?.content?.takeIf { it.isNotBlank() }
            if (slot < 1 || slot in slots || (stableId != null && !stableIds.add(stableId))) return emptyMap()
            slots[slot] = stableId
        }
        return slots
    }

    private fun validateCinema(spec: BackupStoreSpec, part: BackupPart, values: Map<String, BackupValue>) {
        val valid = part == BackupPart.SETTINGS && values.isNotEmpty() && values.all { (key, value) ->
            BackupCatalog.partFor(spec, key) == part && when (key) {
                "enabled" -> value is BackupValue.Flag
                "selection_mode" -> value is BackupValue.Text && value.value in setOf("AUTOMATIC", "ADVANCED")
                "quality" -> value is BackupValue.Text && CinemaQuality.entries.any { it.name == value.value }
                "fallback" -> value is BackupValue.Text && CinemaFallback.entries.any { it.name == value.value }
                "language" -> value is BackupValue.Text && CinemaLanguage.entries.any { it.name == value.value }
                else -> false
            }
        }
        if (!valid) throw BackupFormatException("Invalid portable Cinema settings")
    }

    fun isPartial(written: Int, failed: Int): Boolean = written > 0 && failed > 0

    /** The old file stays whole until the new one is complete. */
    fun writeWhole(file: File, text: String, replace: (File, File) -> Unit = ::renameBackup) {
        writeBytes(file, text.toByteArray(Charsets.UTF_8), replace)
    }

    fun writeWholeBytes(file: File, bytes: ByteArray) {
        val parent = checkNotNull(file.absoluteFile.parentFile)
        val existed = parent.isDirectory
        writeBytes(file, bytes, ::renameBackup)
        syncPath(parent)
        if (!existed) parent.parentFile?.let(::syncPath)
    }

    private fun writeBytes(file: File, bytes: ByteArray, replace: (File, File) -> Unit) {
        val parent = checkNotNull(file.absoluteFile.parentFile)
        parent.mkdirs()
        val temp = File.createTempFile(".backup-", ".part", parent)
        try {
            temp.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            replace(temp, file)
        } finally {
            temp.delete()
        }
    }

    fun syncPath(path: File) {
        val fd = Os.open(path.absolutePath, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(fd)
        } finally {
            Os.close(fd)
        }
    }

    private fun renameBackup(source: File, destination: File) {
        try {
            Os.rename(source.absolutePath, destination.absolutePath)
        } catch (error: ErrnoException) {
            throw IOException("Could not replace backup file", error)
        }
    }

    private fun requireProfile(entry: BackupEntry) {
        if ((entry.profileId ?: 0) < 1) throw BackupFormatException("no profile for ${entry.store}")
    }
}

/**
 * Until personal collection sync/restore has a versioned conflict protocol, an old or different
 * snapshot must not silently replace the protected local blob. Exact round trips remain safe.
 */
internal fun requireCollectionBackupCompatible(before: BackupValue?, incoming: BackupValue?) {
    fun parse(value: BackupValue?): JsonArray? {
        if (value == null) return null
        val text = (value as? BackupValue.Text)?.value ?: throw BackupFormatException("Invalid collection backup")
        return runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull()
            ?: throw BackupFormatException("Invalid collection backup")
    }
    fun hasPersonal(element: kotlinx.serialization.json.JsonElement?): Boolean = when (element) {
        is JsonObject -> element.any { (key, value) ->
            (key in setOf("manualTitles", "excludedAutomaticTitles", "watchedFilter", "sourceWatchedFilters", "loadedTitleOrder", "scoutThemeId") &&
                value != kotlinx.serialization.json.JsonNull) || hasPersonal(value)
        }
        is JsonArray -> element.any(::hasPersonal)
        else -> false
    }
    val old = parse(before)
    val next = parse(incoming)
    if (old != next && (hasPersonal(old) || hasPersonal(next))) {
        throw BackupFormatException("Personal collection restore requires compatible protocol")
    }
}

internal val BackupEntry.isCinemaSettings: Boolean
    get() = kind == BackupStoreKind.PROFILE_STORE && store == CINEMA_SETTINGS_STORE
