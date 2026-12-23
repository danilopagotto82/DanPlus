package com.nuvio.tv.ui.screens.ordemcerta

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.core.ordemcerta.ORDEM_CERTA_NATIVE_HOMOLOGATED
import com.nuvio.tv.core.ordemcerta.OcFamilyConsumer
import com.nuvio.tv.core.ordemcerta.OcFamilyProfile
import com.nuvio.tv.core.ordemcerta.OcFamilyProvider
import com.nuvio.tv.core.ordemcerta.OcKind
import com.nuvio.tv.core.ordemcerta.OcProtectedSession
import com.nuvio.tv.core.ordemcerta.OcQuery
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible

internal val LocalOcFamilyProvider = compositionLocalOf<OcFamilyProvider?> { null }
private val LocalOcFamilyConsumer = compositionLocalOf<OcFamilyConsumer?> { null }

@Composable
internal fun OcFamilySessionHost(content: @Composable () -> Unit) {
    val provider = LocalOcFamilyProvider.current
    if (!ORDEM_CERTA_NATIVE_HOMOLOGATED || provider == null) {
        content()
        return
    }
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
    val manager = remember(entry) { entry.profileManager() }
    val limits = remember(entry) { entry.searchLimits() }
    val profileId by manager.activeProfileId.collectAsStateWithLifecycle()
    val revision by manager.profileSelectionRevision.collectAsStateWithLifecycle()
    val generation by manager.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val ready by manager.activeProfileReady.collectAsStateWithLifecycle()
    val restricted by limits.limits.collectAsStateWithLifecycle()
    val grant by provider.activeGrant.collectAsStateWithLifecycle()
    val scope = OcFamilyProfile(profileId.toString(), revision, generation)
    val accepted = grant?.takeIf {
        ready && restricted[profileId] == null && limits.limitFor(profileId) == null &&
            it.admits(scope, SystemClock.elapsedRealtime())
    }
    val reader = remember(provider, accepted, scope) {
        accepted?.let {
            OcFamilyConsumer(provider, it, scope, currentProfile = {
                val id = manager.activeProfileId.value
                if (!manager.activeProfileReady.value || limits.limitFor(id) != null) null
                else OcFamilyProfile(id.toString(), manager.profileSelectionRevision.value,
                    manager.profileHistoryGenerationChanges.value)
            }, elapsedMs = SystemClock::elapsedRealtime)
        }
    }
    var session by remember(reader) { mutableStateOf<OcProtectedSession?>(null) }
    val revoked = reader?.revocations?.collectAsStateWithLifecycle()?.value
    if (reader != null && accepted != null) {
        DisposableEffect(reader) { onDispose { reader.revoke() } }
        LaunchedEffect(reader) {
            delay((accepted.expiresAtElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            reader.revoke()
            session = null
        }
        LaunchedEffect(reader, revoked) {
            if (revoked == false) {
                try {
                    session = runInterruptible(Dispatchers.IO) { reader.catalog() }?.takeIf { reader.isLive() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    session = null
                }
            } else session = null
        }
    }

    CompositionLocalProvider(
        LocalOcProtectedSession provides session?.takeIf { revoked == false && it.authorizedNow() },
        LocalOcFamilyConsumer provides reader?.takeIf { revoked == false && it.isLive() },
        content = content
    )
}

@Composable
internal fun ocFamilyDetailSession(id: String, type: String): OcProtectedSession? {
    val base = LocalOcProtectedSession.current ?: return null
    val consumer = LocalOcFamilyConsumer.current ?: return base
    val query = remember(id, type) { ocFamilyTitleQuery(id, type) } ?: return null
    var result by remember(base, consumer, query) { mutableStateOf<OcProtectedSession?>(null) }
    LaunchedEffect(base, consumer, query) {
        try {
            result = runInterruptible(Dispatchers.IO) { consumer.lookup(base, query) }
                ?.takeIf { it.authorizedNow() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result = null
        }
    }
    return result?.takeIf { it.authorizedNow() }
}

private fun ocFamilyTitleQuery(id: String, type: String): OcQuery? {
    val queryType = when (type) {
        "movie" -> "movie"
        "series", "tv" -> "series"
        else -> return null
    }
    val provider = when {
        id.matches(Regex("tt[0-9]+")) -> "imdb"
        id.matches(Regex("tmdb:[1-9][0-9]{0,8}")) -> "tmdb"
        else -> return null
    }
    return OcQuery(OcKind.LOOKUP, provider = provider, type = queryType, id = id.removePrefix("tmdb:"))
}
