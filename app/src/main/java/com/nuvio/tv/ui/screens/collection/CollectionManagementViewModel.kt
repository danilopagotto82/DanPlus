package com.nuvio.tv.ui.screens.collection

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.sync.CollectionSyncService
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.ValidationResult
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CollectionCardFormat
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import com.nuvio.tv.data.local.CollectionEditorSession
import com.nuvio.tv.data.local.CollectionRawManagement
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

enum class ImportMode { PASTE, FILE, URL }

data class CollectionManagementUiState(
    val collections: List<Collection> = emptyList(),
    val isLoading: Boolean = true,
    val profileId: Int? = null,
    val profileRevision: Long? = null,
    val snapshotToken: Long = 0,
    val isMutating: Boolean = false,
    val showImportDialog: Boolean = false,
    val importText: String = "",
    val importError: String? = null,
    val exportedJson: String? = null,
    val importMode: ImportMode = ImportMode.FILE,
    val importUrl: String = "",
    val validationResult: ValidationResult? = null,
    val validatedJson: String? = null,
    val isLoadingImport: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class CollectionManagementViewModel @Inject constructor(
    private val collectionsDataStore: CollectionsDataStore,
    private val collectionSyncService: CollectionSyncService,
    private val profileManager: ProfileManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(CollectionManagementUiState())
    val uiState: StateFlow<CollectionManagementUiState> = _uiState.asStateFlow()

    private var session: CollectionEditorSession? = null
    @Volatile private var importSession: CollectionEditorSession? = null
    @Volatile private var importGeneration = 0L
    private var snapshotCounter = 0L

    init {
        viewModelScope.launch {
            combine(profileManager.activeProfileId, profileManager.profileSelectionRevision,
                profileManager.activeProfileReady, profileManager.profiles) { _, _, _, _ ->
                collectionsDataStore.captureCollectionOwner()
            }.distinctUntilChanged().collectLatest { owner ->
                session = null
                importSession = null
                importGeneration++
                _uiState.value = CollectionManagementUiState(profileId = owner?.profileId,
                    profileRevision = owner?.selectionRevision, snapshotToken = ++snapshotCounter,
                    isLoading = owner != null)
                if (owner == null) return@collectLatest
                try {
                    collectionsDataStore.managementSessions(owner).collect { next ->
                        if (collectionsDataStore.collectionOwnerCurrent(owner)) {
                            session = next
                            _uiState.update { it.copy(collections = next.collections, isLoading = false,
                                snapshotToken = ++snapshotCounter) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    session = null
                    _uiState.update { it.copy(isLoading = false, error = conflictMessage()) }
                }
            }
        }
    }

    private fun conflictMessage() = context.getString(R.string.collection_management_conflict)

    private fun currentSession(token: Long): CollectionEditorSession? =
        session?.takeIf { _uiState.value.snapshotToken == token && collectionsDataStore.collectionOwnerCurrent(it.owner) }

    private fun reportConflict() {
        _uiState.update { it.copy(error = conflictMessage()) }
    }

    private fun mutate(token: Long, action: suspend (CollectionEditorSession) -> Boolean) {
        val captured = currentSession(token) ?: run { reportConflict(); return }
        if (_uiState.value.isMutating) return
        _uiState.update { it.copy(isMutating = true, error = null) }
        viewModelScope.launch {
            try {
                if (action(captured) && collectionsDataStore.collectionOwnerCurrent(captured.owner)) {
                    collectionSyncService.triggerPush(expectedProfileId = captured.owner.profileId)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (collectionsDataStore.collectionOwnerCurrent(captured.owner)) reportConflict() }
            finally {
                if (collectionsDataStore.collectionOwnerCurrent(captured.owner)) _uiState.update { it.copy(isMutating = false) }
            }
        }
    }

    internal suspend fun applyDisplayBatch(
        snapshotToken: Long,
        ids: Set<String>,
        viewMode: FolderViewMode?,
        cardFormat: CollectionCardFormat?
    ): Result<Int> {
        return try {
            val captured = requireNotNull(currentSession(snapshotToken))
            val changed = collectionsDataStore.applyManagedDisplayBatch(captured, ids, viewMode, cardFormat)
            if (changed > 0 && collectionsDataStore.collectionOwnerCurrent(captured.owner))
                collectionSyncService.triggerPush(expectedProfileId = captured.owner.profileId)
            Result.success(changed)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /** UI entry is held until folder rendering and old-client sync compatibility are homologated. */
    internal suspend fun editPersonalTitles(profileId: Int, revision: Long, collectionId: String, folderId: String?,
        edit: com.nuvio.tv.data.local.CollectionPersonalEdit): Result<Boolean> {
        return try {
            check(com.nuvio.tv.data.local.COLLECTION_PERSONAL_TITLES_HOMOLOGATED) { "Feature not homologated" }
            check(_uiState.value.profileId == profileId && profileManager.activeProfileId.value == profileId &&
                profileManager.profileSelectionRevision.value == revision)
            val captured = checkNotNull(currentSession(_uiState.value.snapshotToken))
            // Personal fields stay local until the sync contract supports them.
            val limits = checkNotNull(com.nuvio.tv.core.ratinglimit.ratingLimitGateOrNull(context))
            val changed = collectionsDataStore.editPersonalTitles(profileId, revision, collectionId, folderId, edit, captured) {
                limits.limitFor(profileId) == null
            }
            Result.success(changed)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }

    fun deleteCollection(collectionId: String, token: Long) =
        mutate(token) { collectionsDataStore.deleteManagedCollection(it, collectionId) }

    fun moveCollection(collectionId: String, neighborId: String, delta: Int, token: Long) =
        mutate(token) { collectionsDataStore.moveManagedCollection(it, collectionId, neighborId, delta) }

    fun exportCollections(): String {
        val json = getExportJson(_uiState.value.snapshotToken)
        _uiState.update { it.copy(exportedJson = json) }
        return json
    }

    fun clearExported() {
        _uiState.update { it.copy(exportedJson = null) }
    }

    fun showImportDialog(token: Long) {
        importSession = currentSession(token) ?: run { reportConflict(); return }
        importGeneration++
        _uiState.update {
            it.copy(
                showImportDialog = true, importText = "", importError = null,
                importMode = ImportMode.FILE, importUrl = "",
                validationResult = null, validatedJson = null, isLoadingImport = false
            )
        }
    }

    fun hideImportDialog() {
        importSession = null
        importGeneration++
        _uiState.update {
            it.copy(
                showImportDialog = false, importText = "", importError = null,
                importMode = ImportMode.FILE, importUrl = "",
                validationResult = null, validatedJson = null, isLoadingImport = false
            )
        }
    }

    fun updateImportText(text: String) {
        importGeneration++
        _uiState.update { it.copy(importText = text, importError = null, validationResult = null, validatedJson = null,
            isLoadingImport = false) }
    }

    fun importCollections() = confirmImport()

    fun setImportMode(mode: ImportMode) {
        importGeneration++
        _uiState.update {
            it.copy(importMode = mode, importError = null, validationResult = null, validatedJson = null, isLoadingImport = false)
        }
    }

    fun updateImportUrl(url: String) {
        importGeneration++
        _uiState.update {
            it.copy(importUrl = url, importError = null, validationResult = null, validatedJson = null, isLoadingImport = false)
        }
    }

    fun validateJson(json: String) {
        val result = if (json.toByteArray(Charsets.UTF_8).size <= CollectionRawManagement.MAX_IMPORT_BYTES)
            collectionsDataStore.validateCollectionsJson(json) else ValidationResult(false, conflictMessage())
        _uiState.update {
            if (result.valid) {
                it.copy(validationResult = result, validatedJson = json, importError = null)
            } else {
                it.copy(validationResult = null, validatedJson = null, importError = result.error)
            }
        }
    }

    fun validateCurrentText() {
        validateJson(_uiState.value.importText.trim())
    }

    fun handleFileContent(content: String) {
        _uiState.update { it.copy(importText = content) }
        validateJson(content)
    }

    private fun importCurrent(captured: CollectionEditorSession, generation: Long): Boolean =
        importSession === captured && importGeneration == generation && _uiState.value.showImportDialog &&
            collectionsDataStore.collectionOwnerCurrent(captured.owner)

    fun fetchUrl() {
        val captured = importSession ?: return
        val generation = ++importGeneration
        val url = _uiState.value.importUrl.trim()
        if (url.isBlank()) {
            _uiState.update { it.copy(importError = context.getString(R.string.web_import_enter_url)) }
            return
        }
        _uiState.update { it.copy(isLoadingImport = true, importError = null) }
        viewModelScope.launch {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .dns(com.nuvio.tv.core.network.IPv4FirstDns())
                    .socketFactory(com.nuvio.tv.core.network.NoDelaySocketFactory)
                    .callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val request = okhttp3.Request.Builder().url(url).build()
                // Read the body on IO too: execute() only returns the headers.
                val (code, body) = withContext(Dispatchers.IO) {
                    client.newCall(request).execute().use { response ->
                        response.code to if (response.isSuccessful) response.body?.byteStream()?.use(::readBoundedImport).orEmpty() else null
                    }
                }
                if (!importCurrent(captured, generation)) return@launch
                if (body == null) {
                    _uiState.update {
                        it.copy(
                            isLoadingImport = false,
                            importError = context.getString(
                                R.string.collections_import_failed_fetch_http,
                                code
                            )
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(importText = body, isLoadingImport = false) }
                validateJson(body)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (!importCurrent(captured, generation)) return@launch
                _uiState.update {
                    it.copy(
                        isLoadingImport = false,
                        importError = context.getString(
                            R.string.collections_import_failed_fetch_url,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
            }
        }
    }

    fun confirmImport() {
        val captured = importSession ?: return
        if (_uiState.value.isLoadingImport || _uiState.value.isMutating) return
        val json = _uiState.value.validatedJson ?: _uiState.value.importText.trim()
        if (json.isBlank()) {
            _uiState.update { it.copy(importError = context.getString(R.string.collections_import_no_data)) }
            return
        }
        val generation = ++importGeneration
        _uiState.update { it.copy(isMutating = true, isLoadingImport = true, importError = null) }
        viewModelScope.launch {
            try {
                if (!importCurrent(captured, generation)) return@launch
                val changed = collectionsDataStore.importManagedCollections(captured, json) { importCurrent(captured, generation) }
                if (changed && collectionsDataStore.collectionOwnerCurrent(captured.owner))
                    collectionSyncService.triggerPush(expectedProfileId = captured.owner.profileId)
                if (importCurrent(captured, generation)) hideImportDialog()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (importCurrent(captured, generation)) _uiState.update { it.copy(importError = conflictMessage()) }
            } finally {
                if (collectionsDataStore.collectionOwnerCurrent(captured.owner)) _uiState.update { it.copy(isMutating = false) }
                if (importCurrent(captured, generation)) _uiState.update { it.copy(isLoadingImport = false) }
            }
        }
    }

    fun loadFromFile(context: android.content.Context) {
        val captured = importSession ?: return
        val generation = ++importGeneration
        viewModelScope.launch {
            if (!importCurrent(captured, generation)) return@launch
            _uiState.update { it.copy(isLoadingImport = true, importError = null) }
            try {
                val content = withContext(Dispatchers.IO) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        loadFromMediaStoreDownloads(context)
                    } else {
                        loadFromDownloadsDirectory()
                    }
                }
                if (!importCurrent(captured, generation)) return@launch
                if (content == null) {
                    _uiState.update {
                        it.copy(
                            isLoadingImport = false,
                            importError = context.getString(R.string.collections_import_file_not_found_downloads)
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(importText = content, isLoadingImport = false) }
                validateJson(content)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                if (!importCurrent(captured, generation)) return@launch
                _uiState.update {
                    it.copy(
                        isLoadingImport = false,
                        importError = context.getString(
                            R.string.collections_import_failed_read_file,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
            }
        }
    }

    fun getExportJson(token: Long): String =
        collectionsDataStore.exportSession(requireNotNull(currentSession(token)))

    internal fun exportSession(token: Long): CollectionEditorSession = requireNotNull(currentSession(token))
    internal suspend fun exportSessionCurrent(captured: CollectionEditorSession): Boolean =
        collectionsDataStore.sessionCurrent(captured)
    internal fun exportRaw(captured: CollectionEditorSession): String = collectionsDataStore.exportSession(captured)

    private fun readBoundedImport(stream: java.io.InputStream): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(output.size() + count <= CollectionRawManagement.MAX_IMPORT_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toString("UTF-8")
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
    private fun loadFromMediaStoreDownloads(context: android.content.Context): String? {
        val resolver = context.contentResolver
        val uri = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(android.provider.MediaStore.Downloads._ID)
        val selection = "(${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ? OR ${android.provider.MediaStore.Downloads.DISPLAY_NAME} LIKE ?) AND ${android.provider.MediaStore.Downloads.IS_PENDING} = 0"
        val selectionArgs = arrayOf("nuvio-collections.json", "nuvio-collections-%")
        return resolver.query(uri, projection, selection, selectionArgs,
            "${android.provider.MediaStore.Downloads.DATE_ADDED} DESC, ${android.provider.MediaStore.Downloads._ID} DESC")?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(android.provider.MediaStore.Downloads._ID))
                val fileUri = android.content.ContentUris.withAppendedId(uri, id)
                resolver.openInputStream(fileUri)?.use(::readBoundedImport)
            } else null
        }
    }

    private fun loadFromDownloadsDirectory(): String? {
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        val file = java.io.File(downloadsDir, "nuvio-collections.json")
        return if (file.exists()) file.inputStream().use(::readBoundedImport) else null
    }
}
