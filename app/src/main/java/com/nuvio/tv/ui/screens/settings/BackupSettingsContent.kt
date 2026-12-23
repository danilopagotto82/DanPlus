package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.core.backup.DriveJournalOutcome
import com.nuvio.tv.ui.screens.backup.BackupFlow
import com.nuvio.tv.ui.screens.backup.BackupPhoneOverlay
import com.nuvio.tv.ui.screens.backup.BackupViewModel
import com.nuvio.tv.ui.screens.backup.ReturnFocusWhenClosed
import com.nuvio.tv.ui.screens.backup.dateTime

@Composable
internal fun BackupSettingsContent(
    initialFocusRequester: FocusRequester?,
    viewModel: BackupViewModel = hiltViewModel()
) {
    val identity by viewModel.onlineContext.collectAsStateWithLifecycle()
    val onlineDate by viewModel.onlineDate.collectAsStateWithLifecycle()
    val onlineSaveFocus = remember { FocusRequester() }
    val onlineRestoreFocus = remember { FocusRequester() }
    val deviceSaveFocus = remember { FocusRequester() }
    val deviceRestoreFocus = remember { FocusRequester() }
    val driveFocus = remember { FocusRequester() }
    val driveStatus by viewModel.driveStatus.collectAsStateWithLifecycle()
    val driveOutcome by viewModel.driveOutcome.collectAsStateWithLifecycle()
    val driveLastSuccess by viewModel.driveLastSuccess.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        viewModel.setDriveVisible(true)
        onDispose { viewModel.setDriveVisible(false) }
    }
    LaunchedEffect(identity, viewModel.onlineEnabled) { if (identity != null) viewModel.loadOnlineDate() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val nowFocus = remember { FocusRequester() }
    val savePhoneFocus = remember { FocusRequester() }
    val restoreBoxFocus = remember { FocusRequester() }
    val restorePhoneFocus = remember { FocusRequester() }
    var opener by remember { mutableStateOf<FocusRequester?>(null) }
    ReturnFocusWhenClosed(state, opener)
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsDetailHeader(
                title = stringResource(R.string.backup_title),
                subtitle = stringResource(R.string.backup_subtitle)
            )
            SettingsGroupCard(title = stringResource(R.string.backup_group_back_up), signatureAccent = Color(0xFF72DCC0)) {
                SettingsActionRow(
                    title = stringResource(R.string.backup_now),
                    subtitle = stringResource(R.string.backup_now_sub),
                    value = state.lastBackupMs.takeIf { it > 0L }?.let { stringResource(R.string.backup_last, dateTime(context, it)) },
                    onClick = { opener = nowFocus; viewModel.backUpNow() },
                    modifier = Modifier.focusRequester(nowFocus)
                        .then(if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester) else Modifier)
                )
                SettingsToggleRow(
                    title = stringResource(R.string.backup_include_secrets),
                    subtitle = stringResource(R.string.backup_include_secrets_sub),
                    checked = state.includeSecrets,
                    onToggle = { viewModel.setIncludeSecrets(!state.includeSecrets) }
                )
                SettingsActionRow(
                    title = stringResource(R.string.backup_save_phone),
                    subtitle = stringResource(R.string.backup_save_phone_sub),
                    onClick = { opener = savePhoneFocus; viewModel.openPhone(saving = true) },
                    modifier = Modifier.focusRequester(savePhoneFocus)
                )
            }
            SettingsGroupCard(title = stringResource(R.string.backup_group_restore), signatureAccent = Color(0xFF77B9FF)) {
                SettingsActionRow(
                    title = stringResource(R.string.backup_restore_box),
                    subtitle = null,
                    value = state.backups.firstOrNull()?.let { stringResource(R.string.backup_newest, dateTime(context, it.modifiedMs)) },
                    onClick = { opener = restoreBoxFocus; viewModel.openChoose() },
                    modifier = Modifier.focusRequester(restoreBoxFocus)
                )
                SettingsActionRow(
                    title = stringResource(R.string.backup_restore_phone),
                    subtitle = stringResource(R.string.backup_restore_phone_sub),
                    onClick = { opener = restorePhoneFocus; viewModel.openPhone(saving = false) },
                    modifier = Modifier.focusRequester(restorePhoneFocus)
                )
            }
            if (!viewModel.onlineEnabled) {
                SettingsGroupCard(title = stringResource(R.string.backup_online_title)) {
                    SettingsActionRow(
                        title = stringResource(R.string.backup_online_unavailable_title),
                        subtitle = stringResource(R.string.backup_online_unavailable_detail),
                        onClick = {},
                        enabled = false,
                        trailingIcon = null
                    )
                }
            }
            SettingsGroupCard(title = "Google Drive (Conta Google)") {
                val driveSubtitle = when {
                    driveStatus.reconnectRequired -> "Autorização expirada ou revogada. Clique para reconectar sua conta Google."
                    driveStatus.connected -> driveLastSuccess?.let {
                        "Conta Google conectada. Última sincronização: ${dateTime(context, it)}."
                    } ?: "Conta Google conectada. Clique para sincronizar os backups criptografados no Drive."
                    driveStatus.available -> "Usa OAuth oficial do Google (escopo drive.file) com PIN de 12+ dígitos para sincronizar no Drive."
                    else -> "Requer sessão ativa, servidor oficial, modo local desativado e cliente OAuth configurado."
                }
                val driveValue = when {
                    driveStatus.reconnectRequired -> "Reconectar"
                    driveOutcome == DriveJournalOutcome.CONFLICT -> "Conflito"
                    driveOutcome == DriveJournalOutcome.CAPACITY -> "Sem espaço"
                    driveOutcome == DriveJournalOutcome.INVALID -> "PIN/Arquivo inválido"
                    driveStatus.connected -> "Conectado"
                    driveStatus.available -> "Pronto para conectar"
                    else -> "Indisponível"
                }
                SettingsActionRow(
                    title = when {
                        driveStatus.reconnectRequired -> "Reconectar conta Google (OAuth)"
                        driveStatus.connected -> "Sincronizar backup no Google Drive"
                        else -> "Conectar conta Google (OAuth)"
                    },
                    subtitle = driveSubtitle,
                    value = driveValue,
                    onClick = { opener = driveFocus; viewModel.openDriveConnect() },
                    modifier = Modifier.focusRequester(driveFocus)
                )
                if (driveStatus.connected) {
                    SettingsToggleRow(
                        title = "Sincronização automática do Google Drive",
                        subtitle = "Sincroniza automaticamente enquanto a tela de Backup estiver aberta (não roda serviço contínuo em segundo plano).",
                        checked = driveStatus.automatic,
                        onToggle = { viewModel.setDriveAutomatic(!driveStatus.automatic) }
                    )
                    if (driveOutcome == DriveJournalOutcome.CONFLICT) {
                        SettingsActionRow(
                            title = "Resolver conflito do Google Drive",
                            subtitle = "Existe divergência entre este dispositivo e a revisão remota no Drive.",
                            onClick = { opener = driveFocus; viewModel.openDriveConflict() }
                        )
                    }
                    SettingsActionRow(
                        title = "Desconectar conta Google",
                        subtitle = "Desconecta localmente ou revoga o acesso OAuth (seus arquivos no Drive são preservados).",
                        onClick = { opener = driveFocus; viewModel.openDriveDisconnect() }
                    )
                }
            }
            if (false && viewModel.onlineEnabled) {
                SettingsGroupCard(title = stringResource(R.string.backup_online_title)) {
                    val last = onlineDate.takeIf { identity != null && it.identity == identity }?.let { date ->
                        date.lastMs?.let { stringResource(R.string.backup_last, dateTime(context, it)) }
                            ?: date.message?.let { stringResource(it) }
                    }
                    SettingsActionRow(
                        title = stringResource(R.string.backup_online_save),
                        subtitle = last,
                        onClick = { opener = onlineSaveFocus; viewModel.openOnline(saving = true) },
                        modifier = Modifier.focusRequester(onlineSaveFocus)
                    )
                    SettingsActionRow(
                        title = stringResource(R.string.backup_online_restore),
                        subtitle = null,
                        onClick = { opener = onlineRestoreFocus; viewModel.openOnline(saving = false) },
                        modifier = Modifier.focusRequester(onlineRestoreFocus)
                    )
                }
                if (viewModel.deviceBackupEnabled) {
                    SettingsGroupCard(title=stringResource(R.string.device_backup_title)) {
                        SettingsActionRow(title=stringResource(R.string.device_backup_save),
                            subtitle=stringResource(R.string.device_backup_save_sub),
                            onClick={opener=deviceSaveFocus;viewModel.openDeviceBackup(true)},
                            modifier=Modifier.focusRequester(deviceSaveFocus))
                        SettingsActionRow(title=stringResource(R.string.device_backup_restore),
                            subtitle=stringResource(R.string.device_backup_list_sub),
                            onClick={opener=deviceRestoreFocus;viewModel.openDeviceBackup(false)},
                            modifier=Modifier.focusRequester(deviceRestoreFocus))
                    }
                }
            }
        }
        BackupPhoneOverlay(state, viewModel, Modifier.clip(settingsGroupShape()))
    }
    BackupFlow(state, viewModel)
}
