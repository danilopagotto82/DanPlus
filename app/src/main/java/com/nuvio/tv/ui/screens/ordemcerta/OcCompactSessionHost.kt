package com.nuvio.tv.ui.screens.ordemcerta

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.core.ordemcerta.*
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val LocalOcConventionalReader = compositionLocalOf<OcConventionalReader?> { null }
internal val LocalOcDisplayPrefs = compositionLocalOf { OcDisplayPrefs() }

@Composable
internal fun OcCompactSessionHost(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
    val settings = remember(entry) { entry.addonSettings() }
    val profiles = remember(entry) { entry.profileManager() }
    val limits = remember(entry) { entry.searchLimits() }
    val id by profiles.activeProfileId.collectAsStateWithLifecycle()
    val ready by profiles.activeProfileReady.collectAsStateWithLifecycle()
    val revision by profiles.profileSelectionRevision.collectAsStateWithLifecycle()
    val history by profiles.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val restrictions by limits.limits.collectAsStateWithLifecycle()
    val members by profiles.profiles.collectAsStateWithLifecycle()
    val member = members.singleOrNull { it.id == id }
    val owner = remember(id,revision,history,member?.serverProfileId) {
        OcAddonOwner(OcFamilyProfile(id.toString(),revision,history),member?.serverProfileId)
    }
    val allowed = ORDEM_CERTA_NATIVE_HOMOLOGATED && ready && restrictions[id] == null && limits.limitFor(id) == null && member != null && settings.owner() == owner
    val config = key(owner,allowed) {
        remember(owner,allowed) { if (allowed) settings.observe(owner) else kotlinx.coroutines.flow.flowOf(OcAddonConfig()) }
            .collectAsStateWithLifecycle(initialValue = OcAddonConfig()).value
    }
    val display = key(owner,allowed) {
        remember(owner,allowed) { if (allowed) settings.observeDisplay(owner) else kotlinx.coroutines.flow.flowOf(OcDisplayPrefs()) }
            .collectAsStateWithLifecycle(initialValue = OcDisplayPrefs()).value
    }
    val manual by settings.refreshRequests.collectAsStateWithLifecycle()
    val restart = remember(owner,config,manual) { kotlinx.coroutines.flow.MutableStateFlow(0) }
    val restartCount by restart.collectAsStateWithLifecycle()
    val reader = remember(owner,config,allowed,manual,restartCount) {
        val url = ocAnonymousManifestUrl(config.address)
        if (!allowed || !config.enabled || url == null || OcAnonymousRelease.officialManifest == null) null
        else OcConventionalReader(null, owner.profile, OcAnonymousRead(url, entry.catalogRepository(),
            current = { settings.current(owner,config) && settings.refreshRequests.value == manual && restart.value == restartCount },
            onInvalidated = { settings.clear(owner) },
            onSnapshotChanged = { restart.compareAndSet(0,1); Unit }))
    }
    var session by remember(reader) { mutableStateOf<OcProtectedSession?>(null) }
    val expiry = reader?.expiresAtElapsedMs?.collectAsStateWithLifecycle()?.value ?: 0L
    DisposableEffect(owner,reader) {
        onDispose { settings.clear(owner) }
    }
    LaunchedEffect(owner,config,allowed,reader) {
        if (!allowed || !config.enabled) {
            settings.clear(owner)
        } else if (reader == null) {
            settings.publish(owner,false,"Aguardando liberacao do endereco oficial.")
        } else {
            settings.publish(owner,false,"Carregando manifesto...", OcAddonLoadProgress("Carregando manifesto..."))
            try {
                // Parsing, validation and derived shelves must not block the TV UI thread.
                var completedScan: OcAddonLoadProgress? = null
                session = withContext(Dispatchers.IO) {
                    reader.open { progress ->
                        if (progress.completed != null && progress.completed == progress.total) completedScan = progress
                        settings.publish(owner, false, progress.message, progress)
                    }
                }?.takeIf { it.authorizedNow() }
                if (session != null && settings.current(owner, config)) {
                    completedScan?.let { progress ->
                        try { settings.recordCompletedScan(owner, config, progress) { session?.authorizedNow() == true } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* summary persistence must not break the connected catalog */ }
                    }
                }
                settings.publish(owner,session != null,if (session != null) "Cinemateca conectada." else "Manifesto indisponivel. Confira o endereco e tente novamente.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { settings.publish(owner,false,"Manifesto indisponivel.") }
        }
    }
    val admitted = session?.takeIf { expiry > 0L && allowed && it.authorizedNow() }
    CompositionLocalProvider(LocalOcProtectedSession provides admitted,
        LocalOcConventionalReader provides reader, LocalOcDisplayPrefs provides display, content = content)
}

@Composable
internal fun ocCompactDetailSession(id: String, type: String, narrativePreview: Boolean = false): OcProtectedSession? {
    val session = LocalOcProtectedSession.current
    val reader = LocalOcConventionalReader.current
    if (reader != null) {
        val parts = remember(type) { type.split('|', limit = 3) }
        val selection = if (parts.size == 3) parts[1] to parts[2] else null
        val query = remember(id, type) {
            val provider = if (id.matches(Regex("tt[0-9]+"))) "imdb" else if (id.matches(Regex("tmdb:[1-9][0-9]{0,8}"))) "tmdb" else null
            val coordinates = parts[0].split(':')
            val kind = when (coordinates[0]) { "movie" -> "movie"; "series", "tv" -> "series"; "episode" -> "episode"; else -> null }
            val season = if (kind == "episode") coordinates.getOrNull(1)?.toIntOrNull() else null
            val episode = if (kind == "episode") coordinates.getOrNull(2)?.toIntOrNull() else null
            if (provider == null || kind == null || kind == "episode" && (season == null || episode == null)) null
            else runCatching { com.nuvio.tv.core.ordemcerta.OcQuery(
                com.nuvio.tv.core.ordemcerta.OcKind.LOOKUP, provider = provider, type = kind, id = id.removePrefix("tmdb:"),
                season = season, episode = episode) }.getOrNull()
        }
        var result by remember(reader, session, query, selection, narrativePreview) { mutableStateOf<OcProtectedSession?>(null) }
        LaunchedEffect(reader, session, query, selection, narrativePreview) {
            if (session != null && query != null) {
                if (query.type == "episode") delay(250)
                result = reader.lookup(session, query, selection, narrativePreview)
            }
        }
        return result?.takeIf { session != null && it.authorizedNow() }
    }
    return null
}
