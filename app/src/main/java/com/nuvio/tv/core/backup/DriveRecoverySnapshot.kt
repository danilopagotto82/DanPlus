package com.nuvio.tv.core.backup

import com.nuvio.tv.core.player.CinemaFallback
import com.nuvio.tv.core.player.CinemaLanguage
import com.nuvio.tv.core.player.CinemaQuality
import com.nuvio.tv.data.local.CINEMA_SETTINGS_STORE
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal data class DriveRecoveryProfile(
    val name: String,
    val stores: Map<String, Map<String, BackupValue>>
)

internal typealias DriveRecoveryImage = Map<String, DriveRecoveryProfile>

internal data class DriveRecoverySnapshot(
    val namespace: String,
    val publisherDevice: String,
    val parent: String?,
    val createdAtMs: Long,
    val image: DriveRecoveryImage
)

/** A consistent, scoped capture. Empty maps are observed empties. Any unread store must fail the capture. */
internal fun interface DriveRecoverySource {
    suspend fun capture(profiles: Set<String>, stores: Set<String>): DriveRecoveryImage
}

/** Only the explicitly covered LAB stores and keys. Each profile must account for every store. */
internal object DriveRecoverySnapshots {
    private val historyKeys = mapOf(
        BackupHistory.LIBRARY to setOf("library_items", "library_pending_upserts", "library_pending_deletes", "library_mutation_revision"),
        BackupHistory.PROGRESS_STATE to setOf("watch_progress_map", "watch_progress_storage_version"),
        BackupHistory.PROGRESS_RECENT to setOf("watch_progress_map"),
        BackupHistory.PROGRESS_ARCHIVE to setOf("watch_progress_map"),
        BackupHistory.PENDING to setOf("progress_upserts", "progress_deletes", "watched_upserts", "watched_deletes"),
        BackupHistory.WATCHED to setOf("watched_items")
    )
    private val cinemaValues = mapOf(
        "selection_mode" to listOf("AUTOMATIC", "ADVANCED"),
        "quality" to CinemaQuality.entries.map { it.name },
        "language" to CinemaLanguage.entries.map { it.name },
        "fallback" to CinemaFallback.entries.map { it.name }
    )
    val storeKeys = historyKeys + (CINEMA_SETTINGS_STORE to cinemaValues.keys)
    private val contentKey = Regex("[A-Za-z0-9][A-Za-z0-9._:|/-]{0,255}")
    private val libraryFields = setOf(
        "id", "type", "name", "poster", "posterShape", "background", "description", "releaseInfo",
        "imdbRating", "genres", "logo", "addedAt"
    )
    private val watchedKeyFields = setOf("contentId", "season", "episode")
    private val watchedFields = watchedKeyFields + setOf(
        "contentType", "title", "watchedAt", "poster", "releaseInfo", "trackingProviderId", "trackingProviderItemId"
    )
    private val progressFields = watchedKeyFields + setOf(
        "contentType", "name", "poster", "backdrop", "logo", "videoId", "episodeTitle", "position", "duration", "lastWatched",
        "progressPercent", "source", "traktPlaybackId", "traktMovieId", "traktShowId", "traktEpisodeId", "simklPlaybackId",
        "mdbListPlaybackId", "trackingProviderId", "trackingProviderItemId", "completionThresholdOverride", "excludedNextUpSeasons"
    )

    suspend fun capture(source: DriveRecoverySource, consent: DriveRecoveryConsent): DriveRecoveryImage {
        val raw = source.capture(consent.profiles, storeKeys.keys.toSet())
        checkCoverage(raw, consent.profiles)
        return raw.mapValues { (_, profile) ->
            profile.copy(stores = profile.stores.mapValues { (store, values) ->
                val spec = checkNotNull(BackupCatalog.spec(BackupStoreKind.PROFILE_STORE, store))
                val part = part(store)
                val allowed = values.filterKeys { it in storeKeys.getValue(store) }
                val exported = BackupCatalog.exportProfileStore(spec, allowed)[part].orEmpty()
                check(exported.keys == allowed.keys)
                exported
            })
        }.also { validate(it, consent.profiles) }
    }

    fun seal(snapshot: DriveRecoverySnapshot, consent: DriveRecoveryConsent, pin: String): String {
        validateSnapshot(snapshot, consent)
        require(consent.role == DriveRecoveryRole.PUBLISHER && snapshot.publisherDevice == consent.identity.device)
        return PortableBackupEnvelope.sealRecovery(encode(snapshot).toString(), pin)
    }

    fun open(text: String, expectedId: String, consent: DriveRecoveryConsent, pin: String): DriveRecoverySnapshot {
        require(text.length <= PortableBackupEnvelope.MAX_FILE_BYTES && expectedId == recoveryDigest(text))
        val payload = PortableBackupEnvelope.openRecovery(text, pin)
        val root = Json.parseToJsonElement(payload).jsonObject
        val snapshot = DriveRecoverySnapshot(
            root.getValue("namespace").jsonPrimitive.content,
            root.getValue("publisher").jsonPrimitive.content,
            root["parent"]?.jsonPrimitive?.content,
            root.getValue("createdAt").jsonPrimitive.long,
            decodeImage(root)
        )
        // The manual decoder is tolerant. An exact re-encode detects dropped fields, duplicates,
        // rewritten types and unsupported versions before any of the decoded data can be applied.
        require(payload == encode(snapshot).toString())
        validateSnapshot(snapshot, consent)
        return snapshot
    }

    private fun encode(snapshot: DriveRecoverySnapshot): JsonObject = buildJsonObject {
        put("version", 1)
        put("namespace", snapshot.namespace)
        put("publisher", snapshot.publisherDevice)
        put("createdAt", snapshot.createdAtMs)
        snapshot.parent?.let { put("parent", it) }
        encodeImage(snapshot.image).forEach { (key, value) -> put(key, value) }
    }

    fun encodeImage(image: DriveRecoveryImage): JsonObject = buildJsonObject {
        val profiles = image.toSortedMap()
        put("profiles", buildJsonObject { profiles.forEach { (id, profile) -> put(id, profile.name) } })
        put("stores", BackupFormat.encodeEntries(profiles.values.flatMapIndexed { index, profile ->
            profile.stores.toSortedMap().map { (name, values) ->
                BackupEntry(BackupStoreKind.PROFILE_STORE, name, index + 1, values)
            }
        }))
    }

    fun decodeImage(root: JsonObject): DriveRecoveryImage {
        val profiles = root.getValue("profiles").jsonObject.toSortedMap()
        val entries = BackupFormat.decodeEntries(root.getValue("stores")).groupBy { it.profileId }
        return profiles.entries.mapIndexed { index, (id, name) ->
            id to DriveRecoveryProfile(name.jsonPrimitive.content, entries[index + 1].orEmpty().associate { it.store to it.values })
        }.toMap()
    }

    private fun validateSnapshot(snapshot: DriveRecoverySnapshot, consent: DriveRecoveryConsent) {
        require(snapshot.namespace == consent.namespace && snapshot.createdAtMs > 0)
        require(snapshot.publisherDevice == consent.publisherDevice)
        require(snapshot.parent == null || recoveryRevisionId.matches(snapshot.parent))
        validate(snapshot.image, consent.profiles)
        require(snapshot.image.values.any { profile -> profile.stores.values.any { it.isNotEmpty() } })
    }

    private fun checkCoverage(image: DriveRecoveryImage, profiles: Set<String>) {
        require(image.keys == profiles && image.values.all { it.stores.keys == storeKeys.keys })
    }

    private fun validate(image: DriveRecoveryImage, profiles: Set<String>) {
        checkCoverage(image, profiles)
        for (profile in image.values) {
            require(profile.name.isNotBlank() && profile.name.length <= 128)
            for ((store, values) in profile.stores) {
                val spec = checkNotNull(BackupCatalog.spec(BackupStoreKind.PROFILE_STORE, store))
                require(values.all { (key, value) ->
                    key in storeKeys.getValue(store) && BackupCatalog.partFor(spec, key) == part(store) &&
                        validValue(store, key, value)
                })
                if (store in historyKeys) require(BackupHistory.scrub(values) == values)
            }
        }
    }

    private fun validValue(store: String, key: String, value: BackupValue): Boolean = when {
        store == CINEMA_SETTINGS_STORE -> (value as? BackupValue.Text)?.value in cinemaValues.getValue(key)
        key == "watch_progress_storage_version" -> (value as? BackupValue.Whole)?.value == 1
        key == "watch_progress_map" -> value is BackupValue.Text && historyObject(value.value)?.all { (id, item) ->
            contentKey.matches(id) && validProgress(item as? JsonObject)
        } == true
        key == "library_mutation_revision" -> value is BackupValue.Big && value.value >= 0
        else -> value is BackupValue.Texts && value.value.all { validHistoryItem(key, it) }
    }

    private fun validHistoryItem(key: String, raw: String): Boolean {
        if (key == "progress_deletes") return contentKey.matches(raw)
        val item = historyObject(raw) ?: return false
        return when (key) {
            "library_items" -> item.hasId("id") && item.hasText("type") && item.onlyFields(libraryFields, "genres")
            "library_pending_upserts", "library_pending_deletes" ->
                item.hasId("contentId") && item.hasText("contentType") && item.onlyFields(setOf("contentId", "contentType"))
            "watched_items" -> validWatched(item)
            "watched_deletes" -> validWatchedKey(item)
            "progress_upserts" -> item.keys == setOf("key", "progress") &&
                item.hasId("key") && validProgress(item["progress"] as? JsonObject)
            "watched_upserts" -> item.keys == setOf("key", "item") &&
                validWatchedKey(item["key"] as? JsonObject) && validWatched(item["item"] as? JsonObject)
            else -> false
        }
    }

    private fun validProgress(item: JsonObject?) = item != null && item.hasId("contentId") && item.hasText("contentType") &&
        listOf("position", "duration", "lastWatched").all { item.hasTime(it) } &&
        item.onlyFields(progressFields, "excludedNextUpSeasons")

    private fun validWatched(item: JsonObject?) = item != null && item.hasId("contentId") && item.hasText("contentType") &&
        item.hasTime("watchedAt") && item.onlyFields(watchedFields)

    private fun validWatchedKey(item: JsonObject?) = item != null && item.hasId("contentId") && item.onlyFields(watchedKeyFields)

    private fun historyObject(raw: String): JsonObject? = Json.parseToJsonElement(raw) as? JsonObject

    private fun JsonObject.onlyFields(fields: Set<String>, arrayField: String? = null): Boolean = all { (key, value) ->
        key in fields && if (key == arrayField) value is JsonArray && value.all(::portableScalar) else portableScalar(value)
    }

    private fun portableScalar(element: JsonElement) =
        element is JsonPrimitive && (!element.isString || "://" !in element.content)

    private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.hasId(field: String) = text(field)?.let(contentKey::matches) == true
    private fun JsonObject.hasText(field: String) = text(field)?.isNotBlank() == true
    private fun JsonObject.hasTime(field: String) =
        (get(field) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it >= 0 } == true

    private fun part(store: String) = if (store in historyKeys) BackupPart.HISTORY else BackupPart.SETTINGS
}
