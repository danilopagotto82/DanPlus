package com.nuvio.tv.core.assessment

import com.google.gson.Gson
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.DebridStreamAudioChannel
import com.nuvio.tv.domain.model.DebridStreamAudioTag
import com.nuvio.tv.domain.model.DebridStreamEncode
import com.nuvio.tv.domain.model.DebridStreamLanguage
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamQuality
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamSortCriterion
import com.nuvio.tv.domain.model.DebridStreamSortDirection
import com.nuvio.tv.domain.model.DebridStreamSortKey
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.data.local.DeniedCodecHandling
import com.nuvio.tv.data.local.Dv7HandlingMode
import com.nuvio.tv.data.local.FrameRateMatchingMode
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.SurroundChannelTarget
import com.nuvio.tv.data.local.SurroundFormatMode
import com.nuvio.tv.data.local.VodCacheSizeMode
import com.nuvio.tv.ui.screens.settings.MemoryBudget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Apply path for the device assessment.
 *
 *  - Writes go through the existing public setters, so each keeps its own
 *    coercions and side effects.
 *  - Order matters: setNuvioPerformanceModeEnabled(true) rewrites the whole
 *    buffer/parallel set, so it goes first. Min buffer is written before max
 *    because setBufferMaxBufferMs clamps to the stored min.
 *  - Before the first write the touchable settings are saved per profile as a
 *    JSON snapshot; revert restores them and clears the snapshot, so it always
 *    undoes the most recent apply.
 *  - Only plan fields (null = untouched) and the selected profile are written.
 */
object DeviceAssessmentApplier {
    // Serialize assessment Apply/Revert sequences; ordinary setting edits retain their existing behavior.
    private val mutation = Mutex()

    private val requiredSnapshotKeys = listOf(
        "nuvioPerformanceModeEnabled",
        "bufferEngineEnabled",
        "parallelNetworkEnabled",
        "bufferBudgetManaged",
        "allowLargeTargetBuffer",
        "targetBufferSizeMb",
        "minBufferMs",
        "maxBufferMs",
        "bufferForPlaybackMs",
        "bufferForPlaybackAfterRebufferMs",
        "useParallelConnections",
        "parallelConnectionCount",
        "parallelChunkSizeKb",
        "vodCacheEnabled",
        "vodCacheSizeMode",
        "frameRateMatchingMode",
        "resolutionMatchingEnabled",
        "dv7HandlingMode",
        "dv5ToDv81Enabled",
        "stripHdr10PlusSei",
        "forceOpticalPassthrough"
    )

    private val requiredBooleanSnapshotKeys = listOf(
        "nuvioPerformanceModeEnabled",
        "bufferEngineEnabled",
        "parallelNetworkEnabled",
        "bufferBudgetManaged",
        "allowLargeTargetBuffer",
        "useParallelConnections",
        "vodCacheEnabled",
        "resolutionMatchingEnabled",
        "dv5ToDv81Enabled",
        "stripHdr10PlusSei",
        "forceOpticalPassthrough"
    )

    private val requiredIntSnapshotKeys = listOf(
        "targetBufferSizeMb",
        "minBufferMs",
        "maxBufferMs",
        "bufferForPlaybackMs",
        "bufferForPlaybackAfterRebufferMs",
        "parallelConnectionCount",
        "parallelChunkSizeKb"
    )

    private val requiredAudioPresetBooleanKeys = listOf(
        "systemPassthrough",
        "dtsHdTv",
        "arcSoundbar",
        "ac3",
        "eac3",
        "trueHd",
        "dts",
        "dtsHd"
    )

    private val requiredSourcePreferenceKeys = listOf(
        "maxResults",
        "maxPerResolution",
        "maxPerQuality",
        "sizeMinGb",
        "sizeMaxGb",
        "preferredResolutions",
        "requiredResolutions",
        "excludedResolutions",
        "preferredQualities",
        "requiredQualities",
        "excludedQualities",
        "preferredVisualTags",
        "requiredVisualTags",
        "excludedVisualTags",
        "preferredAudioTags",
        "requiredAudioTags",
        "excludedAudioTags",
        "preferredAudioChannels",
        "requiredAudioChannels",
        "excludedAudioChannels",
        "preferredEncodes",
        "requiredEncodes",
        "excludedEncodes",
        "preferredLanguages",
        "requiredLanguages",
        "excludedLanguages",
        "preferredSubtitleLanguages",
        "requiredSubtitleLanguages",
        "preferredReleaseGroups",
        "requiredReleaseGroups",
        "excludedReleaseGroups",
        "sortCriteria",
        "trashDefaultsVersion",
        "preferConfirmedCache"
    )

    private fun hasStrictBoolean(obj: JSONObject, key: String): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return false
        val v = obj.opt(key)
        return v is Boolean
    }

    private fun hasStrictInt(obj: JSONObject, key: String): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return false
        val v = obj.opt(key)
        return when (v) {
            is Int -> true
            is Long -> v in Int.MIN_VALUE..Int.MAX_VALUE
            else -> false
        }
    }

    private fun hasNonBlankString(obj: JSONObject, key: String): Boolean {
        if (!obj.has(key) || obj.isNull(key)) return false
        val v = obj.opt(key)
        return v is String && v.isNotBlank()
    }

    private fun isValidJsonArrayOfEnums(
        obj: JSONObject,
        key: String,
        resolver: (String) -> Boolean
    ): Boolean {
        val arr = obj.opt(key) as? JSONArray ?: return false
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            if (item !is String || item.isBlank() || !resolver(item)) return false
        }
        return true
    }

    private fun isValidJsonArrayOfStrings(obj: JSONObject, key: String): Boolean {
        val arr = obj.opt(key) as? JSONArray ?: return false
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            if (item !is String || item.isBlank()) return false
        }
        return true
    }

    private fun isValidSortCriteriaArray(obj: JSONObject, key: String): Boolean {
        val arr = obj.opt(key) as? JSONArray ?: return false
        for (i in 0 until arr.length()) {
            val elem = arr.opt(i) as? JSONObject ?: return false
            if (!hasNonBlankString(elem, "key") ||
                runCatching { DebridStreamSortKey.valueOf(elem.getString("key")) }.isFailure) {
                return false
            }
            if (!hasNonBlankString(elem, "direction") ||
                runCatching { DebridStreamSortDirection.valueOf(elem.getString("direction")) }.isFailure) {
                return false
            }
        }
        return true
    }

    private fun isValidAudioPresetObject(presetObj: JSONObject?): Boolean {
        if (presetObj == null) return false
        if (!hasNonBlankString(presetObj, "mode") ||
            runCatching { SurroundFormatMode.valueOf(presetObj.getString("mode")) }.isFailure) {
            return false
        }
        if (!hasNonBlankString(presetObj, "channels") ||
            runCatching { SurroundChannelTarget.valueOf(presetObj.getString("channels")) }.isFailure) {
            return false
        }
        if (!hasNonBlankString(presetObj, "handling") ||
            runCatching { DeniedCodecHandling.valueOf(presetObj.getString("handling")) }.isFailure) {
            return false
        }
        if (!requiredAudioPresetBooleanKeys.all { hasStrictBoolean(presetObj, it) }) {
            return false
        }
        return runCatching { AssessmentAudioPreset.read(presetObj) }.isSuccess
    }

    private fun isValidSourcePreferenceObject(prefObj: JSONObject?): Boolean {
        if (prefObj == null) return false
        if (!requiredSourcePreferenceKeys.all { prefObj.has(it) && !prefObj.isNull(it) }) {
            return false
        }
        if (!hasStrictInt(prefObj, "maxResults") ||
            !hasStrictInt(prefObj, "maxPerResolution") ||
            !hasStrictInt(prefObj, "maxPerQuality") ||
            !hasStrictInt(prefObj, "sizeMinGb") ||
            !hasStrictInt(prefObj, "sizeMaxGb") ||
            !hasStrictInt(prefObj, "trashDefaultsVersion") ||
            !hasStrictBoolean(prefObj, "preferConfirmedCache")) {
            return false
        }
        val listKeys = listOf(
            "preferredResolutions", "requiredResolutions", "excludedResolutions",
            "preferredQualities", "requiredQualities", "excludedQualities",
            "preferredVisualTags", "requiredVisualTags", "excludedVisualTags",
            "preferredAudioTags", "requiredAudioTags", "excludedAudioTags",
            "preferredAudioChannels", "requiredAudioChannels", "excludedAudioChannels",
            "preferredEncodes", "requiredEncodes", "excludedEncodes",
            "preferredLanguages", "requiredLanguages", "excludedLanguages",
            "preferredSubtitleLanguages", "requiredSubtitleLanguages",
            "preferredReleaseGroups", "requiredReleaseGroups", "excludedReleaseGroups",
            "sortCriteria"
        )
        if (!listKeys.all { prefObj.opt(it) is JSONArray }) return false
        for (k in listOf("preferredResolutions", "requiredResolutions", "excludedResolutions")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamResolution.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredQualities", "requiredQualities", "excludedQualities")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamQuality.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredVisualTags", "requiredVisualTags", "excludedVisualTags")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamVisualTag.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredAudioTags", "requiredAudioTags", "excludedAudioTags")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamAudioTag.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredAudioChannels", "requiredAudioChannels", "excludedAudioChannels")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamAudioChannel.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredEncodes", "requiredEncodes", "excludedEncodes")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamEncode.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredLanguages", "requiredLanguages", "excludedLanguages")) {
            if (!isValidJsonArrayOfEnums(prefObj, k) { runCatching { DebridStreamLanguage.valueOf(it) }.isSuccess }) return false
        }
        for (k in listOf("preferredSubtitleLanguages", "requiredSubtitleLanguages", "preferredReleaseGroups", "requiredReleaseGroups", "excludedReleaseGroups")) {
            if (!isValidJsonArrayOfStrings(prefObj, k)) return false
        }
        if (!isValidSortCriteriaArray(prefObj, "sortCriteria")) return false
        val parsed = runCatching {
            Gson().fromJson(prefObj.toString(), DebridStreamPreferences::class.java)
        }.getOrNull() ?: return false
        return parsed.preferredResolutions.isNotEmpty() || prefObj.getJSONArray("preferredResolutions").length() == 0
    }

    internal fun hasValidManualSnapshot(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        val snap = runCatching { JSONObject(json) }.getOrNull() ?: return false
        if (!requiredSnapshotKeys.all { snap.has(it) && !snap.isNull(it) }) return false
        if (!requiredBooleanSnapshotKeys.all { hasStrictBoolean(snap, it) }) return false
        if (!requiredIntSnapshotKeys.all { hasStrictInt(snap, it) }) return false
        if (snap.has("backBufferDurationMs")) {
            if (snap.isNull("backBufferDurationMs") || !hasStrictInt(snap, "backBufferDurationMs")) return false
        }
        val vodValid = hasNonBlankString(snap, "vodCacheSizeMode") &&
            runCatching { VodCacheSizeMode.valueOf(snap.getString("vodCacheSizeMode")) }.isSuccess
        val afrValid = hasNonBlankString(snap, "frameRateMatchingMode") &&
            runCatching { FrameRateMatchingMode.valueOf(snap.getString("frameRateMatchingMode")) }.isSuccess
        val dv7Valid = hasNonBlankString(snap, "dv7HandlingMode") &&
            runCatching { Dv7HandlingMode.valueOf(snap.getString("dv7HandlingMode")) }.isSuccess
        if (!vodValid || !afrValid || !dv7Valid) return false

        if (snap.has("assessmentAudioPresetV1")) {
            if (snap.isNull("assessmentAudioPresetV1")) return false
            val audioObj = snap.opt("assessmentAudioPresetV1") as? JSONObject ?: return false
            if (!isValidAudioPresetObject(audioObj)) return false
        }

        val hasSourceBefore = snap.has("sourcePreferencesBefore")
        val hasSourceAfter = snap.has("sourcePreferencesAfter")
        if (hasSourceBefore || hasSourceAfter) {
            if (!hasSourceBefore || !hasSourceAfter) return false
            if (snap.isNull("sourcePreferencesBefore") || snap.isNull("sourcePreferencesAfter")) return false
            val beforeObj = snap.opt("sourcePreferencesBefore") as? JSONObject ?: return false
            val afterObj = snap.opt("sourcePreferencesAfter") as? JSONObject ?: return false
            if (!isValidSourcePreferenceObject(beforeObj) || !isValidSourcePreferenceObject(afterObj)) {
                return false
            }
        }
        return true
    }

    /**
     * Preserves the initial manual baseline across successive CI-AURA applications.
     * Existing manual PlayerSettings values are never overwritten by a later assessment apply;
     * only newly affected source preferences or audio preset baselines are attached if absent.
     */
    internal fun mergeBaselineSnapshot(
        existingRaw: String?,
        before: PlayerSettings,
        sourcePlan: AssessmentSourcePlan? = null,
        audioChanged: Boolean = false
    ): String {
        if (!hasValidManualSnapshot(existingRaw)) {
            return snapshotJson(before, sourcePlan, audioChanged)
        }
        val existing = JSONObject(requireNotNull(existingRaw))
        var updated = false
        if (sourcePlan != null && sourcePlan.fields.isNotEmpty()) {
            val gson = Gson()
            if (!existing.has("sourcePreferencesBefore")) {
                existing.put("sourcePreferencesBefore", JSONObject(gson.toJson(sourcePlan.before)))
                updated = true
            }
            existing.put("sourcePreferencesAfter", JSONObject(gson.toJson(sourcePlan.recommended)))
            updated = true
        }
        if (audioChanged && !existing.has("assessmentAudioPresetV1")) {
            existing.put("assessmentAudioPresetV1", AssessmentAudioPreset.capture(before).json())
            updated = true
        }
        return if (updated) existing.toString() else requireNotNull(existingRaw)
    }

    data class ApplyOutcome(val writtenCount: Int)
    internal class StaleAssessment : IllegalStateException()

    @androidx.annotation.OptIn(UnstableApi::class)
    internal suspend fun applyIfCurrent(
        dataStore: PlayerSettingsDataStore, plan: AssessmentApplyPlan,
        profile: IntentProfileOption?, safeLimitMb: Int, profileId: Int,
        isCurrent: () -> Boolean
    ): ApplyOutcome = mutation.withLock {
        // Recheck after waiting for another mutation, before snapshot creation or any setting write.
        if (!isCurrent()) throw StaleAssessment()
        applyOwned(dataStore, plan, profile, safeLimitMb, profileId) {
            if (!isCurrent()) throw StaleAssessment()
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    internal suspend fun applyValidated(
        dataStore: PlayerSettingsDataStore, plan: AssessmentApplyPlan,
        profile: IntentProfileOption?, safeLimitMb: Int, profileId: Int,
        inputs: AssessmentInputs, isCurrent: () -> Boolean
    ): ApplyOutcome = mutation.withLock {
        if (!isCurrent()) throw StaleAssessment()
        applyOwned(dataStore, plan, profile, safeLimitMb, profileId) { before ->
            val (savedSettings, source) = dataStore.assessmentInputValuesForProfile(profileId).first()
            if (profileId != dataStore.activeProfileId || !inputs.matches(before, source) ||
                !inputs.matches(savedSettings, source) || !isCurrent())
                throw StaleAssessment()
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    internal suspend fun applyWithSources(
        dataStore: PlayerSettingsDataStore,
        sourceStore: DebridSettingsDataStore,
        plan: AssessmentApplyPlan,
        sourcePlan: AssessmentSourcePlan,
        profile: IntentProfileOption?,
        safeLimitMb: Int,
        profileId: Int,
        inputs: AssessmentInputs?,
        isCurrent: () -> Boolean
    ): ApplyOutcome = mutation.withLock {
        if (!isCurrent()) throw StaleAssessment()
        applyOwned(dataStore, plan, profile, safeLimitMb, profileId, sourceStore, sourcePlan, isCurrent) { before ->
            if (inputs != null) {
                val (savedSettings, diagnostics) = dataStore.assessmentInputValuesForProfile(profileId).first()
                if (!inputs.matches(before, diagnostics) || !inputs.matches(savedSettings, diagnostics)) {
                    throw StaleAssessment()
                }
            }
            if (!isCurrent()) throw StaleAssessment()
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun apply(
        dataStore: PlayerSettingsDataStore,
        plan: AssessmentApplyPlan,
        profile: IntentProfileOption?,
        safeLimitMb: Int,
        profileId: Int = dataStore.activeProfileId
    ): ApplyOutcome = mutation.withLock {
        applyOwned(dataStore, plan, profile, safeLimitMb, profileId)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private suspend fun applyOwned(
        dataStore: PlayerSettingsDataStore, plan: AssessmentApplyPlan,
        profile: IntentProfileOption?, safeLimitMb: Int, profileId: Int,
        sourceStore: DebridSettingsDataStore? = null,
        sourcePlan: AssessmentSourcePlan? = null,
        sourceCurrent: () -> Boolean = { true },
        validateBeforeWrite: suspend (PlayerSettings) -> Unit = {}
    ): ApplyOutcome {
        val before = dataStore.playerSettingsForProfile(profileId).first()
        validateBeforeWrite(before)
        val sourceChanges = sourcePlan?.takeIf { it.fields.isNotEmpty() }
        val previousRaw = dataStore.assessmentRevertSnapshotForProfile(profileId).first()
        val previousCiAuraActive = dataStore.ciAuraActiveForProfile(profileId).first()
        if (previousCiAuraActive && !hasValidManualSnapshot(previousRaw)) {
            throw StaleAssessment()
        }
        val targetSnapshot = mergeBaselineSnapshot(
            existingRaw = previousRaw,
            before = before,
            sourcePlan = sourceChanges,
            audioChanged = plan.audioPreset != null
        )
        var written = 0
        if (sourceChanges == null) {
            if (targetSnapshot != previousRaw) {
                dataStore.setAssessmentRevertSnapshot(targetSnapshot, profileId = profileId)
            }
            if (!previousCiAuraActive) {
                dataStore.setCiAuraActive(true, profileId = profileId)
            }
        } else {
            val store = checkNotNull(sourceStore)
            // Keep the existing manual baseline and CI-AURA state intact if the source CAS is refused.
            withContext(NonCancellable) {
                if (!sourceCurrent()) throw StaleAssessment()
                if (targetSnapshot != previousRaw) {
                    dataStore.setAssessmentRevertSnapshot(targetSnapshot, profileId = profileId)
                }
                val accepted = try {
                    store.updateAssessmentStreamPreferences(profileId, sourceChanges.before, sourceCurrent) {
                        sourceChanges.recommended
                    }
                } catch (error: Exception) {
                    dataStore.setAssessmentRevertSnapshot(previousRaw, profileId = profileId)
                    dataStore.setCiAuraActive(previousCiAuraActive, profileId = profileId)
                    throw error
                }
                if (!accepted) {
                    dataStore.setAssessmentRevertSnapshot(previousRaw, profileId = profileId)
                    dataStore.setCiAuraActive(previousCiAuraActive, profileId = profileId)
                    throw StaleAssessment()
                }
                if (!previousCiAuraActive) {
                    dataStore.setCiAuraActive(true, profileId = profileId)
                }
            }
            written = sourceChanges.fields.size
        }

        suspend fun step(block: suspend () -> Unit) {
            block()
            written += 1
        }

        // 1. Performance mode first: enabling it rewrites the buffer set.
        plan.nuvioPerformanceModeEnabled?.let { step { dataStore.setNuvioPerformanceModeEnabled(it, profileId = profileId) } }
        // 2. Masters and budget mode.
        plan.bufferEngineEnabled?.let { step { dataStore.setBufferEngineEnabled(it, profileId = profileId) } }
        plan.parallelNetworkEnabled?.let { step { dataStore.setParallelNetworkEnabled(it, profileId = profileId) } }
        plan.bufferBudgetManaged?.let { step { dataStore.setBufferBudgetManaged(it, profileId = profileId) } }
        // 3. Slider range before the value that needs it.
        plan.allowLargeTargetBuffer?.let { step { dataStore.setAllowLargeTargetBuffer(it, profileId = profileId) } }
        plan.targetBufferSizeMb?.let { step { dataStore.setBufferTargetSizeMb(it, profileId = profileId) } }
        // 4. Profile trio (min BEFORE max), then the max cap.
        profile?.let {
            step { dataStore.setBufferMinBufferMs(it.minBufferMs, profileId = profileId) }
            step { dataStore.setBufferForPlaybackMs(it.initialBufferMs, profileId = profileId) }
            step { dataStore.setBufferForPlaybackAfterRebufferMs(it.rebufferMs, profileId = profileId) }
        }
        plan.maxBufferMs?.let { newMax ->
            if (profile == null && before.bufferSettings.minBufferMs > newMax) {
                // Max setter clamps to >= stored min; honour the intent by
                // lowering the min with it.
                step { dataStore.setBufferMinBufferMs(newMax, profileId = profileId) }
            }
            step { dataStore.setBufferMaxBufferMs(newMax, profileId = profileId) }
        }
        // 5. Parallel pipe.
        plan.useParallelConnections?.let { step { dataStore.setUseParallelConnections(it, profileId = profileId) } }
        plan.parallelConnectionCount?.let { step { dataStore.setParallelConnectionCount(it, profileId = profileId) } }
        plan.parallelChunkSizeKb?.let { step { dataStore.setParallelChunkSizeKb(it, profileId = profileId) } }
        // 6. VOD, display, DV, audio route.
        plan.vodCacheEnabled?.let { step { dataStore.setVodCacheEnabled(it, profileId = profileId) } }
        plan.vodCacheSizeMode?.let { step { dataStore.setVodCacheSizeMode(it, profileId = profileId) } }
        plan.frameRateMatchingMode?.let { step { dataStore.setFrameRateMatchingMode(it, profileId = profileId) } }
        plan.resolutionMatchingEnabled?.let { step { dataStore.setResolutionMatchingEnabled(it, profileId = profileId) } }
        plan.dv7HandlingMode?.let { step { dataStore.setDv7HandlingMode(it, profileId = profileId) } }
        plan.dv5ToDv81Enabled?.let { step { dataStore.setDv5ToDv81Enabled(it, profileId = profileId) } }
        plan.stripHdr10PlusSei?.let { step { dataStore.setStripHdr10PlusSei(it, profileId = profileId) } }
        plan.forceOpticalPassthrough?.let { step { dataStore.setForceOpticalPassthrough(it, profileId = profileId) } }
        plan.audioPreset?.let { step { dataStore.setAssessmentAudioPreset(it, profileId) } }

        // Pre-commit safe-limit re-check ("recommend to safe"). Read
        // the settled state back and confirm the native footprint - target
        // buffer plus parallel overhead - fits the safe budget; clamp the
        // target down to the largest fitting step if not. Reading BACK rather
        // than trusting the plan is deliberate: enabling performance mode
        // presets target = safeLimitMb and 4c/16 parallel, and the plan only
        // rewrites a field when its recommendation differs from the PRE-apply
        // value, so a recommendation equal to the pre-preset value can leave
        // the preset's over-budget target in place. The MIN_BUFFER_MB floor is
        // preserved: on a device where overhead alone already exceeds safe (the
        // engine's deliberate constrained-device fallback) the clamp settles on
        // MIN_BUFFER_MB and does not fight it. No-op on the normal path, where
        // the engine already sized the target to safe minus overhead.
        val after = dataStore.playerSettingsForProfile(profileId).first()
        val afterOverheadMb = if (AssessmentBufferRules.parallelInUse(after.parallelNetworkEnabled, after.useParallelConnections)) {
            MemoryBudget.parallelOverheadMb(
                after.parallelConnectionCount,
                (after.parallelChunkSizeKb + 1023) / 1024
            )
        } else {
            0
        }
        val maxSafeTargetMb =
            (((safeLimitMb - afterOverheadMb) / MemoryBudget.BUFFER_STEP_MB) * MemoryBudget.BUFFER_STEP_MB)
                .coerceAtLeast(MemoryBudget.MIN_BUFFER_MB)
        // With Managed memory budget on the app sizes the buffer, and a size set earlier stays for when it is turned off.
        if (!after.bufferBudgetManaged && after.bufferSettings.targetBufferSizeMb > maxSafeTargetMb) {
            step { dataStore.setBufferTargetSizeMb(maxSafeTargetMb, profileId = profileId) }
        }

        return ApplyOutcome(writtenCount = written)
    }

    /** Restores every captured field; returns false when no snapshot exists. */
    suspend fun revert(dataStore: PlayerSettingsDataStore, profileId: Int = dataStore.activeProfileId): Boolean =
        mutation.withLock { revertOwned(dataStore, profileId) }

    internal suspend fun revertWithSources(
        dataStore: PlayerSettingsDataStore, sourceStore: DebridSettingsDataStore, profileId: Int, isCurrent: () -> Boolean
    ): Boolean = mutation.withLock {
        if (!isCurrent()) throw StaleAssessment()
        revertOwned(dataStore, profileId, sourceStore, isCurrent)
    }

    private suspend fun revertOwned(
        dataStore: PlayerSettingsDataStore, profileId: Int,
        sourceStore: DebridSettingsDataStore? = null, isCurrent: () -> Boolean = { true }
    ): Boolean {
        val json = dataStore.assessmentRevertSnapshotForProfile(profileId).first() ?: return false
        if (!hasValidManualSnapshot(json)) return false
        val snap = runCatching { JSONObject(json) }.getOrNull() ?: return false

        if (snap.has("sourcePreferencesBefore") && snap.has("sourcePreferencesAfter")) {
            val store = sourceStore ?: return false
            val gson = Gson()
            val before = gson.fromJson(snap.getJSONObject("sourcePreferencesBefore").toString(), DebridStreamPreferences::class.java)
            val after = gson.fromJson(snap.getJSONObject("sourcePreferencesAfter").toString(), DebridStreamPreferences::class.java)
            val sourcePlan = AssessmentSourcePlan(before, after)
            if (!store.updateAssessmentStreamPreferences(profileId, expected = null, isCurrent = isCurrent, update = sourcePlan::restore)) {
                throw StaleAssessment()
            }
        } else if (!isCurrent()) {
            throw StaleAssessment()
        }

        // The mode preset below also rewrites rewind duration. Older snapshots
        // did not capture it, so preserve the current value before that setter
        // runs; its original pre-assessment value cannot be recovered.
        val backBufferDurationMs = if (snap.has("backBufferDurationMs")) {
            snap.getInt("backBufferDurationMs")
        } else {
            dataStore.playerSettingsForProfile(profileId).first().bufferSettings.backBufferDurationMs
        }

        // Same locked order as apply. The snapshot is internally consistent
        // (min <= max), and min is written first, so the mutual clamps in the
        // buffer setters settle on the captured values.
        dataStore.setNuvioPerformanceModeEnabled(snap.getBoolean("nuvioPerformanceModeEnabled"), profileId = profileId)
        dataStore.setBufferEngineEnabled(snap.getBoolean("bufferEngineEnabled"), profileId = profileId)
        dataStore.setParallelNetworkEnabled(snap.getBoolean("parallelNetworkEnabled"), profileId = profileId)
        dataStore.setBufferBudgetManaged(snap.getBoolean("bufferBudgetManaged"), profileId = profileId)
        dataStore.setAllowLargeTargetBuffer(snap.getBoolean("allowLargeTargetBuffer"), profileId = profileId)
        dataStore.setBufferTargetSizeMb(snap.getInt("targetBufferSizeMb"), profileId = profileId)
        dataStore.setBufferMinBufferMs(snap.getInt("minBufferMs"), profileId = profileId)
        dataStore.setBufferForPlaybackMs(snap.getInt("bufferForPlaybackMs"), profileId = profileId)
        dataStore.setBufferForPlaybackAfterRebufferMs(snap.getInt("bufferForPlaybackAfterRebufferMs"), profileId = profileId)
        dataStore.setBufferMaxBufferMs(snap.getInt("maxBufferMs"), profileId = profileId)
        dataStore.setBufferBackBufferDurationMs(backBufferDurationMs, profileId = profileId)
        dataStore.setUseParallelConnections(snap.getBoolean("useParallelConnections"), profileId = profileId)
        dataStore.setParallelConnectionCount(snap.getInt("parallelConnectionCount"), profileId = profileId)
        dataStore.setParallelChunkSizeKb(snap.getInt("parallelChunkSizeKb"), profileId = profileId)
        dataStore.setVodCacheEnabled(snap.getBoolean("vodCacheEnabled"), profileId = profileId)
        dataStore.setVodCacheSizeMode(VodCacheSizeMode.valueOf(snap.getString("vodCacheSizeMode")), profileId = profileId)
        dataStore.setFrameRateMatchingMode(FrameRateMatchingMode.valueOf(snap.getString("frameRateMatchingMode")), profileId = profileId)
        dataStore.setResolutionMatchingEnabled(snap.getBoolean("resolutionMatchingEnabled"), profileId = profileId)
        dataStore.setDv7HandlingMode(Dv7HandlingMode.valueOf(snap.getString("dv7HandlingMode")), profileId = profileId)
        dataStore.setDv5ToDv81Enabled(snap.getBoolean("dv5ToDv81Enabled"), profileId = profileId)
        dataStore.setStripHdr10PlusSei(snap.getBoolean("stripHdr10PlusSei"), profileId = profileId)
        dataStore.setForceOpticalPassthrough(snap.getBoolean("forceOpticalPassthrough"), profileId = profileId)
        // Only snapshots written by the explicit audio assessment carry this object.
        snap.optJSONObject("assessmentAudioPresetV1")?.let {
            dataStore.setAssessmentAudioPreset(AssessmentAudioPreset.read(it), profileId)
        }

        // Disable CI-AURA application before clearing the snapshot so recommendations are never auto-reapplied.
        dataStore.setCiAuraActive(false, profileId = profileId)
        dataStore.setAssessmentRevertSnapshot(null, profileId = profileId)
        return true
    }

    private fun snapshotJson(s: PlayerSettings, sourcePlan: AssessmentSourcePlan? = null, audioChanged: Boolean = false): String = JSONObject().apply {
        put("timestampMs", System.currentTimeMillis())
        if (audioChanged) put("assessmentAudioPresetV1", AssessmentAudioPreset.capture(s).json())
        if (sourcePlan != null) {
            val gson = Gson()
            put("sourcePreferencesBefore", JSONObject(gson.toJson(sourcePlan.before)))
            put("sourcePreferencesAfter", JSONObject(gson.toJson(sourcePlan.recommended)))
        }
        put("nuvioPerformanceModeEnabled", s.nuvioPerformanceModeEnabled)
        put("bufferEngineEnabled", s.bufferEngineEnabled)
        put("parallelNetworkEnabled", s.parallelNetworkEnabled)
        put("bufferBudgetManaged", s.bufferBudgetManaged)
        put("allowLargeTargetBuffer", s.allowLargeTargetBuffer)
        put("targetBufferSizeMb", s.bufferSettings.targetBufferSizeMb)
        put("minBufferMs", s.bufferSettings.minBufferMs)
        put("maxBufferMs", s.bufferSettings.maxBufferMs)
        put("backBufferDurationMs", s.bufferSettings.backBufferDurationMs)
        put("bufferForPlaybackMs", s.bufferSettings.bufferForPlaybackMs)
        put("bufferForPlaybackAfterRebufferMs", s.bufferSettings.bufferForPlaybackAfterRebufferMs)
        put("useParallelConnections", s.useParallelConnections)
        put("parallelConnectionCount", s.parallelConnectionCount)
        put("parallelChunkSizeKb", s.parallelChunkSizeKb)
        put("enableHttp2", false)
        put("vodCacheEnabled", s.vodCacheEnabled)
        put("vodCacheSizeMode", s.vodCacheSizeMode.name)
        put("frameRateMatchingMode", s.frameRateMatchingMode.name)
        put("resolutionMatchingEnabled", s.resolutionMatchingEnabled)
        put("dv7HandlingMode", s.dv7HandlingMode.name)
        put("dv5ToDv81Enabled", s.dv5ToDv81Enabled)
        put("stripHdr10PlusSei", s.stripHdr10PlusSei)
        put("forceOpticalPassthrough", s.forceOpticalPassthrough)
    }.toString()
}
