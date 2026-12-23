package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.nuvio.tv.core.ordemcerta.*
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.account.InputField
import com.nuvio.tv.ui.screens.ordemcerta.OcProfileRouteEntryPoint
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OcAddonSettingsContent(initialFocusRequester: FocusRequester?) {
    val context = LocalContext.current.applicationContext
    val entry = remember(context) { EntryPointAccessors.fromApplication(context, OcProfileRouteEntryPoint::class.java) }
    val settings = remember(entry) { entry.addonSettings() }
    val manager = remember(entry) { entry.profileManager() }
    val id by manager.activeProfileId.collectAsStateWithLifecycle()
    val revision by manager.profileSelectionRevision.collectAsStateWithLifecycle()
    val history by manager.profileHistoryGenerationChanges.collectAsStateWithLifecycle()
    val ready by manager.activeProfileReady.collectAsStateWithLifecycle()
    val members by manager.profiles.collectAsStateWithLifecycle()
    val member = members.singleOrNull { it.id == id }
    val owner = remember(id,revision,history,member?.serverProfileId) {
        OcAddonOwner(OcFamilyProfile(id.toString(),revision,history),member?.serverProfileId)
    }
    val restrictions by entry.searchLimits().limits.collectAsStateWithLifecycle()
    val allowed = ready && member != null && restrictions[id] == null && settings.owner() == owner
    val loadedConfig: OcAddonConfig? = key(owner,allowed) {
        remember(owner,allowed) { if (allowed) settings.observe(owner) else kotlinx.coroutines.flow.flowOf<OcAddonConfig?>(null) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val config = loadedConfig ?: OcAddonConfig()
    val loadedDisplay: OcDisplayPrefs? = key(owner,allowed) {
        remember(owner,allowed) { if (allowed) settings.observeDisplay(owner) else kotlinx.coroutines.flow.flowOf<OcDisplayPrefs?>(null) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val display = loadedDisplay ?: OcDisplayPrefs()
    val canEdit = allowed && loadedConfig != null
    val status by settings.status.collectAsStateWithLifecycle()
    val scanSummary = key(owner, allowed) {
        remember(owner, allowed) { if (allowed) settings.observeScanSummary(owner)
            else kotlinx.coroutines.flow.flowOf<OcScanSummary?>(null) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    val scope = rememberCoroutineScope()
    var edit by remember(owner) { mutableStateOf(false) }
    var input by remember(owner,config.address) { mutableStateOf(config.address) }
    var error by remember(owner) { mutableStateOf(false) }
    var busy by remember(owner) { mutableStateOf(false) }
    fun save(next: OcAddonConfig) {
        if (!canEdit || busy) return
        busy = true
        scope.launch {
            try { error = !settings.save(owner,next); if (!error) edit = false }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    fun saveDisplay(next: OcDisplayPrefs) {
        if (!canEdit || loadedDisplay == null || busy) return
        busy = true
        scope.launch {
            try { error = !settings.saveDisplay(owner,next) }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Ordem Certa", style = androidx.tv.material3.MaterialTheme.typography.headlineSmall)
        Text("Cinema por universos e jornadas. Sem login adicional.",
            color = com.nuvio.tv.ui.theme.NuvioTheme.colors.TextSecondary)
        SettingsGroupCard(title = "Cat\u00e1logo e conex\u00e3o") {
        if (config.enabled && status.owner == owner) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                com.nuvio.tv.ui.screens.ordemcerta.OcConnectionBadge(status.message, status.ready, status.progress != null)
                status.progress?.let { progress ->
                    Text("CINEMA SCAN SIGNATURE", color = androidx.compose.ui.graphics.Color(0xFFD4AF37))
                    androidx.compose.animation.Crossfade(targetState = progress.title, label = "catalogScan") { title ->
                        Text(title ?: "Lendo catalogos...", color = androidx.compose.ui.graphics.Color(0xFFF3E5AB), maxLines = 2)
                    }
                    val fraction = progress.fraction
                    if (fraction == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    else {
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = androidx.compose.ui.graphics.Color(0xFF75D9BA))
                        Text("${progress.completed}/${progress.total} universos", color = androidx.compose.ui.graphics.Color(0xFF75D9BA))
                    }
                }
            }
        }
        if (config.enabled && allowed) scanSummary?.let { summary ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Resumo da Cinemateca", color = androidx.compose.ui.graphics.Color(0xFFD4AF37))
                Text("Última leitura concluída: ${summary.completed}/${summary.total} grupos do catálogo",
                    color = androidx.compose.ui.graphics.Color(0xFF75D9BA))
                summary.previous?.let { previous ->
                    val delta = summary.completed - previous
                    Text(if (delta == 0) "Sem alteração na quantidade de grupos"
                        else "Quantidade anterior: $previous · Variação: ${if (delta > 0) "+" else ""}$delta")
                }
                Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(summary.updatedAt)),
                    color = com.nuvio.tv.ui.theme.NuvioTheme.colors.TextSecondary)
            }
        }
        SettingsToggleRow(title = "Ativar neste perfil",
            subtitle = if (config.enabled) "Catálogo habilitado" else "Catálogo desabilitado",
            checked = config.enabled, enabled = canEdit && !busy,
            modifier = if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier,
            onToggle = { save(config.copy(enabled = !config.enabled)) })
        val official = OcAnonymousRelease.officialManifest
        SettingsActionRow(title = "Endereço do catálogo",
            subtitle = if (config.address == official) "Endereço oficial" else "Endereço personalizado",
            onClick = { input = config.address; error = false; edit = true }, enabled = canEdit && !busy)
        SettingsActionRow(title = "Restaurar endereço oficial", subtitle = null,
            onClick = { if (official != null) save(config.copy(address = official)) },
            enabled = official != null && canEdit && !busy)
        if (official == null) Text("Endereço candidato; liberação online pendente.")
        if (official != null && config.enabled) {
            SettingsActionRow(
                title = if (status.ready) "Recarregar manifesto" else "Tentar novamente",
                subtitle = if (status.ready) "Verificar atualiza\u00e7\u00f5es do cat\u00e1logo" else null,
                onClick = { settings.retry(owner) },
                enabled = canEdit && !busy
            )
        }
        }
        val editable = canEdit && loadedDisplay != null && !busy
        SettingsGroupCard(title = "Cinemateca", subtitle = "Escolha as se\u00e7\u00f5es que aparecem neste perfil.") {
            SettingsToggleRow("Cronologias completas recomendadas", null, display.recommended,
                enabled = editable && (!display.recommended || display.single || display.multiple),
                onToggle = { saveDisplay(display.copy(recommended = !display.recommended)) })
            SettingsToggleRow("Uma ordem para seguir", null, display.single,
                enabled = editable && (!display.single || display.recommended || display.multiple),
                onToggle = { saveDisplay(display.copy(single = !display.single)) })
            SettingsToggleRow("Universos com v\u00e1rias jornadas", null, display.multiple,
                enabled = editable && (!display.multiple || display.recommended || display.single),
                onToggle = { saveDisplay(display.copy(multiple = !display.multiple)) })
        }
        SettingsGroupCard(title = "Dentro dos universos", subtitle = "A jornada principal permanece acess\u00edvel.") {
            SettingsToggleRow("Jornadas alternativas", null, display.alternatives,
                enabled = editable, onToggle = { saveDisplay(display.copy(alternatives = !display.alternatives)) })
            SettingsToggleRow("Ordem de lan\u00e7amento", null, display.release,
                enabled = editable, onToggle = { saveDisplay(display.copy(release = !display.release)) })
            SettingsActionRow("Restaurar visibilidade padr\u00e3o", null,
                enabled = editable, onClick = { saveDisplay(OcDisplayPrefs()) })
        }
        if (error && !edit) Text("Não foi possível salvar. Confira o perfil e o endereço.")
    }
    if (edit) NuvioDialog(title = "Endereco do manifesto", onDismiss = { edit = false }) {
        InputField(value = input, onValueChange = { input = it; error = false }, placeholder = "https://.../addon/oc/v1/manifest.json",
            keyboardType = KeyboardType.Uri, isPassword = false)
        if (error) Text("Endereco invalido ou perfil alterado.")
        Button(onClick = { save(config.copy(address = input.trim())) },
            enabled = !busy && ocAnonymousManifestUrl(input) != null && canEdit) { Text("Salvar") }
    }
}
