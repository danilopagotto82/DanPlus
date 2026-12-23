package com.nuvio.tv.ui.screens.backup

import android.Manifest
import android.text.format.DateFormat
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.backup.BackupCrypto
import com.nuvio.tv.core.backup.BackupDocument
import com.nuvio.tv.core.backup.BackupHistory
import com.nuvio.tv.core.backup.BackupPart
import com.nuvio.tv.core.backup.PortableBackupEnvelope
import com.nuvio.tv.core.backup.OnlineRestoreSelection
import com.nuvio.tv.core.backup.PortableKey
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.PinPad
import com.nuvio.tv.ui.components.pinAfterKey
import com.nuvio.tv.ui.screens.addon.QrCodeOverlay
import com.nuvio.tv.ui.screens.profile.ProfilePinBoxes
import com.nuvio.tv.ui.screens.profile.label
import com.nuvio.tv.ui.screens.settings.SettingsActionRow
import com.nuvio.tv.ui.screens.settings.SettingsDialogActionButton
import com.nuvio.tv.ui.screens.settings.SettingsDialogActionRow
import com.nuvio.tv.ui.screens.settings.SettingsToggleRow
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Date

/** Puts focus back on the row that opened a dialog, the QR panel or the PIN screen once it closes. */
@Composable
internal fun ReturnFocusWhenClosed(state: BackupUiState, opener: FocusRequester?) {
    val open = state.dialog != null || state.pin != null || state.busy
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            wasOpen = true
            return@LaunchedEffect
        }
        if (!wasOpen || opener == null) return@LaunchedEffect
        wasOpen = false
        kotlinx.coroutines.delay(150)
        runCatching { opener.requestFocus() }
    }
}

/** The QR overlay for the phone page, drawn over whatever holds the flow. */
@Composable
internal fun BackupPhoneOverlay(state: BackupUiState, viewModel: BackupViewModel, modifier: Modifier = Modifier) {
    val phone = state.dialog as? BackupDialog.Phone ?: return
    // The page closes when Arc leaves the screen, not only when the code is closed.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.dismissDialog() }
    QrCodeOverlay(
        qrBitmap = phone.qr,
        serverUrl = phone.url,
        instruction = stringResource(
            if (phone.saving) R.string.backup_phone_save_instruction else R.string.backup_phone_restore_instruction
        ),
        onClose = viewModel::dismissDialog,
        modifier = modifier
    )
}

/** Every dialog of backing up and restoring, shared by Settings and the first sign-in screen. */
@Composable
internal fun BackupFlow(state: BackupUiState, viewModel: BackupViewModel) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.permissionResult(granted)
    }
    val export = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"), viewModel::exportPortable
    )
    LaunchedEffect(state.needsPermission) {
        if (state.needsPermission) permission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    state.pin?.let { step ->
        BackupPinOverlay(
            step = step,
            busy = state.busy,
            errorMessage = state.pinError,
            onClearError = viewModel::clearPinError,
            onSubmit = viewModel::pinEntered,
            onSkip = viewModel::pinSkipped
        )
        return
    }

    if (state.busy) {
        NuvioDialog(onDismiss = {}, title = stringResource(R.string.backup_title), subtitle = stringResource(R.string.backup_working)) {}
        return
    }

    when (val dialog = state.dialog) {
        null, is BackupDialog.Phone -> Unit
        is BackupDialog.OnlineSave -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_online_save),
            subtitle = stringResource(R.string.backup_online_save_confirm)
        ) {
            val cancel = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsToggleRow(
                    title = stringResource(R.string.backup_online_credentials),
                    subtitle = stringResource(R.string.backup_online_credentials_sub),
                    checked = dialog.credentials,
                    onToggle = viewModel::toggleOnlineCredentials
                )
                SettingsDialogActionRow {
                    SettingsDialogActionButton(stringResource(R.string.action_cancel), viewModel::dismissDialog,
                        modifier = Modifier.focusRequester(cancel))
                    SettingsDialogActionButton(stringResource(R.string.backup_online_continue), viewModel::confirmOnlineSave)
                }
            }
            LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
        }
        is BackupDialog.OnlineRestore -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_online_restore),
            subtitle = stringResource(R.string.backup_online_restore_confirm)
        ) {
            val cancel = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsDialogActionButton(stringResource(R.string.action_cancel), viewModel::dismissDialog,
                    modifier = Modifier.focusRequester(cancel))
                SettingsDialogActionButton(
                    stringResource(R.string.backup_online_current, dateTime(context, dialog.metadata.current.savedAtMs)),
                    { viewModel.confirmOnlineRestore(previous = false) }
                )
                dialog.metadata.previous?.let {
                    SettingsDialogActionButton(
                        stringResource(R.string.backup_online_previous, dateTime(context, it.savedAtMs)),
                        { viewModel.confirmOnlineRestore(previous = true) }
                    )
                }
            }
            LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
        }
        is BackupDialog.OnlinePreview -> OnlineRestoreChoices(dialog, viewModel::dismissDialog, viewModel::applyOnlinePreview)
        is BackupDialog.DeviceSave -> NuvioDialog(
            onDismiss = viewModel::dismissDialog, title = stringResource(R.string.device_backup_save),
            subtitle = stringResource(R.string.device_backup_save_sub)
        ) {
            var name by remember(dialog.identity) { mutableStateOf(dialog.identity.name) }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.device_backup_name),color=NuvioTheme.colors.TextSecondary)
                BasicTextField(value=name,onValueChange={name=it.take(120)},singleLine=true,
                    modifier=Modifier.fillMaxWidth().padding(12.dp),
                    textStyle=MaterialTheme.typography.bodyMedium.copy(color=NuvioTheme.colors.TextPrimary),
                    cursorBrush=SolidColor(Color.White))
                Text("${dialog.identity.device.manufacturer} · ${dialog.identity.device.model}",color=NuvioTheme.colors.TextSecondary)
                SettingsDialogActionRow {
                    SettingsDialogActionButton(stringResource(R.string.action_cancel),viewModel::dismissDialog)
                    SettingsDialogActionButton(stringResource(R.string.backup_online_continue),{viewModel.confirmDeviceSave(name)})
                }
            }
        }
        is BackupDialog.DeviceList -> NuvioDialog(
            onDismiss=viewModel::dismissDialog,title=stringResource(R.string.device_backup_restore),
            subtitle=stringResource(R.string.device_backup_list_sub),width=620.dp
        ) {
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if (dialog.devices.isEmpty()) Text(stringResource(R.string.backup_online_empty),color=NuvioTheme.colors.TextSecondary)
                dialog.devices.forEach { device ->
                    val matches=device.identity.matchesHardware(dialog.identity)
                    val exact=device.identity.installation==dialog.identity.installation
                    val label=stringResource(if(exact) R.string.device_backup_this_device else if(matches)
                        R.string.device_backup_compatible else R.string.device_backup_incompatible)
                    SettingsActionRow(title=device.identity.name,
                        subtitle="${device.identity.device.manufacturer} · ${device.identity.device.model} · $label",
                        value=dateTime(context,device.metadata.current.savedAtMs),enabled=matches,
                        onClick={viewModel.confirmDeviceRestore(device,false)})
                    device.metadata.previous?.let { previous ->
                        SettingsActionRow(title=stringResource(R.string.backup_online_previous,dateTime(context,previous.savedAtMs)),
                            subtitle=device.identity.name,enabled=matches,onClick={viewModel.confirmDeviceRestore(device,true)})
                    }
                }
                SettingsDialogActionButton(stringResource(R.string.action_cancel),viewModel::dismissDialog)
            }
        }
        is BackupDialog.DevicePreview -> NuvioDialog(
            onDismiss=viewModel::dismissDialog,title=stringResource(R.string.device_backup_restore),
            subtitle=stringResource(if(dialog.preview.matchingHardware) R.string.device_backup_confirm else R.string.device_backup_incompatible),
            width=580.dp
        ) {
            var selected by remember(dialog.preview) { mutableStateOf(dialog.preview.profiles.keys.toSet()) }
            Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(dialog.preview.snapshot.identity.name,color=NuvioTheme.colors.TextPrimary)
                if (!dialog.preview.sameInstallation) Text(stringResource(R.string.device_backup_cross_warning),color=NuvioTheme.colors.Warning)
                dialog.preview.profiles.forEach { (id,name) ->
                    SettingsToggleRow(title=name,subtitle=null,checked=id in selected,
                        enabled=dialog.preview.matchingHardware,onToggle={
                            selected=if(id in selected) selected-id else selected+id
                        })
                }
                SettingsDialogActionRow {
                    SettingsDialogActionButton(stringResource(R.string.action_cancel),viewModel::dismissDialog)
                    if (dialog.preview.matchingHardware && selected.isNotEmpty()) {
                        SettingsDialogActionButton(stringResource(R.string.device_backup_apply),{viewModel.applyDevicePreview(selected)})
                    }
                }
            }
        }
        is BackupDialog.DriveChallenge -> Dialog(
            onDismissRequest = viewModel::dismissDialog,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            QrCodeOverlay(
                qrBitmap = dialog.qr,
                serverUrl = "${dialog.url}  |  Código: ${dialog.userCode}",
                instruction = "Escaneie o QR ou acesse o endereço acima e informe o código ${dialog.userCode} na sua conta Google.",
                onClose = viewModel::dismissDialog
            )
        }
        is BackupDialog.DriveConflict -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = "Conflito no Google Drive",
            subtitle = "Escolha qual versão das preferências manter na sincronização do Google Drive."
        ) {
            val keepLocalFocus = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsDialogActionButton(
                    text = "Manter dados deste dispositivo",
                    onClick = { viewModel.resolveDriveConflict(null) },
                    modifier = Modifier.focusRequester(keepLocalFocus)
                )
                dialog.preview.remote.keys.sorted().forEach { deviceId ->
                    SettingsDialogActionButton(
                        text = "Usar versão remota ($deviceId)",
                        onClick = { viewModel.resolveDriveConflict(deviceId) }
                    )
                }
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = viewModel::dismissDialog
                )
            }
            LaunchedEffect(Unit) { runCatching { keepLocalFocus.requestFocus() } }
        }
        is BackupDialog.DriveDisconnect -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = "Desconectar Google Drive",
            subtitle = "Desconectar localmente mantém seus arquivos no Drive. Revogar também remove a autorização na conta Google."
        ) {
            val cancelFocus = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsDialogActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = viewModel::dismissDialog,
                    modifier = Modifier.focusRequester(cancelFocus)
                )
                SettingsDialogActionButton(
                    text = "Desconectar localmente",
                    onClick = { viewModel.confirmDriveDisconnect(revoke = false) }
                )
                SettingsDialogActionButton(
                    text = "Revogar acesso no Google e desconectar",
                    onClick = { viewModel.confirmDriveDisconnect(revoke = true) }
                )
            }
            LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        }
        is BackupDialog.PortableExport -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_export_encrypted),
            subtitle = stringResource(R.string.dp401_drive_save)
        ) {
            val filesFocus = remember { FocusRequester() }
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.ml06_export_document), {
                    try {
                        export.launch(dialog.filename)
                    } catch (_: android.content.ActivityNotFoundException) {
                        viewModel.portablePickerUnavailable()
                    }
                }, modifier = Modifier.focusRequester(filesFocus))
                SettingsDialogActionButton(
                    stringResource(R.string.backup_also_phone), viewModel::sendPortableToPhone
                )
            }
            LaunchedEffect(Unit) { runCatching { filesFocus.requestFocus() } }
        }
        is BackupDialog.Message -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_title),
            subtitle = dialog.text
        ) {
            val close = remember { FocusRequester() }
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.action_close), viewModel::dismissDialog, modifier = Modifier.focusRequester(close))
            }
            LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
        }
        is BackupDialog.Saved -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_saved_title),
            subtitle = stringResource(R.string.backup_saved_where, dialog.saved.file.displayName.removeSuffix(".json"))
        ) {
            val parts = dialog.saved.document.header.parts
            val focus = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (BackupPart.PROFILES in parts || BackupPart.SETTINGS in parts) {
                    SummaryRow(stringResource(R.string.backup_part_profiles), dialog.saved.document.header.profileNames.joinToString(", "))
                }
                if (BackupPart.SETTINGS in parts) {
                    SummaryRow(stringResource(R.string.backup_part_settings), stringResource(R.string.backup_part_settings_sub))
                }
                if (BackupPart.HISTORY in parts) {
                    val counts = remember(dialog.saved) {
                        BackupHistory.counts(dialog.saved.document.entries[BackupPart.HISTORY].orEmpty())
                    }
                    SummaryRow(
                        stringResource(R.string.backup_part_history),
                        stringResource(R.string.backup_part_history_counts, counts.saved, counts.watched, counts.inProgress)
                    )
                }
                if (BackupPart.SECRETS in parts) {
                    SummaryRow(stringResource(R.string.backup_part_secrets), stringResource(R.string.backup_part_secrets_saved))
                }
                viewModel.sections.filter { it.id in dialog.saved.document.header.sections }.forEach { section ->
                    SummaryRow(stringResource(section.titleRes), stringResource(section.subtitleRes))
                }
                if (BackupPart.DEVICE in parts) {
                    SummaryRow(stringResource(R.string.backup_part_device), dialog.saved.document.header.device.model)
                }
                SummaryRow(
                    stringResource(R.string.backup_supporter),
                    stringResource(if (dialog.saved.supporter) R.string.backup_supporter_yes else R.string.backup_supporter_no)
                )
            }
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.backup_export_encrypted), {
                    viewModel.requestPortableExport(dialog.saved)
                })
                SettingsDialogActionButton(stringResource(R.string.backup_done), viewModel::dismissDialog)
                SettingsDialogActionButton(
                    stringResource(R.string.backup_also_phone),
                    { viewModel.openPhone(saving = true) },
                    primary = true,
                    modifier = Modifier.focusRequester(focus)
                )
            }
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        }
        is BackupDialog.Choose -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_choose_title),
            subtitle = if (dialog.items.isEmpty()) stringResource(R.string.backup_choose_none) else null
        ) {
            val first = remember { FocusRequester() }
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (dialog.items.isEmpty()) {
                    SettingsActionRow(
                        title = stringResource(R.string.backup_restore_phone),
                        subtitle = stringResource(R.string.backup_restore_phone_sub),
                        onClick = { viewModel.openPhone(saving = false) },
                        modifier = Modifier.focusRequester(first)
                    )
                }
                dialog.items.forEachIndexed { index, item ->
                    val header = item.document?.header
                    SettingsActionRow(
                        title = dateTime(context, header?.createdAtMs?.takeIf { it > 0 } ?: item.file.modifiedMs),
                        subtitle = listOfNotNull(
                            header?.device?.model?.takeIf { it.isNotBlank() },
                            header?.profileNames?.takeIf { it.isNotEmpty() }?.joinToString(", ")
                        ).joinToString(" · ").ifBlank { item.file.displayName },
                        onClick = { viewModel.pick(item) },
                        modifier = if (index == 0) Modifier.focusRequester(first) else Modifier
                    )
                }
            }
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.action_cancel), viewModel::dismissDialog)
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
        is BackupDialog.Restore -> RestoreDialog(dialog.document, viewModel)
        BackupDialog.WhereFrom -> NuvioDialog(
            onDismiss = viewModel::dismissDialog,
            title = stringResource(R.string.backup_signin_button),
            subtitle = stringResource(R.string.backup_where_sub)
        ) {
            val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) viewModel.openPortable(uri)
            }
            val first = remember { FocusRequester() }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.backups.firstOrNull()?.let { newest ->
                    SettingsActionRow(
                        title = stringResource(R.string.backup_where_box),
                        subtitle = stringResource(R.string.backup_newest, dateTime(context, newest.modifiedMs)),
                        onClick = viewModel::openChoose,
                        modifier = Modifier.focusRequester(first)
                    )
                }
                SettingsActionRow(
                    title = stringResource(R.string.ml06_import_document),
                    subtitle = stringResource(R.string.dp401_drive),
                    onClick = {
                        try {
                            import.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        } catch (_: android.content.ActivityNotFoundException) {
                            android.widget.Toast.makeText(context, R.string.ml06_export_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                SettingsActionRow(
                    title = stringResource(R.string.backup_where_phone),
                    subtitle = stringResource(R.string.backup_where_phone_sub),
                    onClick = { viewModel.openPhone(saving = false) },
                    modifier = if (state.backups.isEmpty()) Modifier.focusRequester(first) else Modifier
                )
            }
            SettingsDialogActionRow {
                SettingsDialogActionButton(stringResource(R.string.action_cancel), viewModel::dismissDialog)
            }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        }
    }
}

@Composable
private fun OnlineRestoreChoices(
    dialog: BackupDialog.OnlinePreview,
    onDismiss: () -> Unit,
    onConfirm: (OnlineRestoreSelection) -> Unit
) {
    val profiles = dialog.profiles.keys.intersect(dialog.availableProfiles)
    var keys by remember(dialog) { mutableStateOf(emptySet<PortableKey>()) }
    var settings by remember(dialog) { mutableStateOf(true) }
    var extras by remember(dialog) { mutableStateOf(false) }
    val cancel = remember { FocusRequester() }
    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.backup_online_restore),
        subtitle = stringResource(R.string.backup_online_preview),
        width = 560.dp
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 310.dp)) {
            item {
                SettingsToggleRow(stringResource(R.string.backup_online_restore_settings), null, settings, { settings = !settings })
            }
            if (dialog.hasExtras) item {
                SettingsToggleRow(stringResource(R.string.backup_online_restore_extras), null, extras, { extras = !extras })
            }
            items(dialog.profiles.entries.toList(), key = { "profile-${it.key}" }) { (id, name) ->
                val available = id in dialog.availableProfiles
                SettingsToggleRow(
                    title = name.ifBlank { stringResource(R.string.profile_default_name, dialog.profiles.keys.indexOf(id) + 1) },
                    subtitle = if (available) null else stringResource(R.string.backup_online_profiles),
                    checked = id in profiles,
                    onToggle = {},
                    enabled = false
                )
            }
            items(dialog.keys.sortedBy { it.ordinal }, key = { it.name }) { key ->
                SettingsToggleRow(
                    title = key.label(),
                    subtitle = if (key.global) stringResource(R.string.backup_online_global_key) else null,
                    checked = key in keys,
                    onToggle = { keys = if (key in keys) keys - key else keys + key }
                )
            }
        }
        val ready = profiles.size == 1 && (settings || extras || keys.isNotEmpty())
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.action_cancel), onDismiss,
                modifier = Modifier.focusRequester(cancel))
            SettingsDialogActionButton(stringResource(R.string.backup_online_apply_selection), {
                onConfirm(OnlineRestoreSelection(profiles, keys, settings, extras))
            }, enabled = ready)
        }
    }
    LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
}

@Composable
private fun SummaryRow(title: String, subtitle: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = NuvioTheme.spacing.lg, vertical = NuvioTheme.spacing.xs)) {
        Text(text = title, style = androidx.tv.material3.MaterialTheme.typography.bodyLarge, color = NuvioTheme.colors.TextPrimary)
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = androidx.tv.material3.MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RestoreDialog(document: BackupDocument, viewModel: BackupViewModel) {
    val context = LocalContext.current
    val header = document.header
    val available = buildList {
        if (document.entries[BackupPart.PROFILES].orEmpty().isNotEmpty()) add(BackupPart.PROFILES)
        if (document.entries[BackupPart.SETTINGS].orEmpty().isNotEmpty()) add(BackupPart.SETTINGS)
        if (document.entries[BackupPart.HISTORY].orEmpty().isNotEmpty()) add(BackupPart.HISTORY)
        if (document.sealedSecrets != null) add(BackupPart.SECRETS)
        if (document.entries[BackupPart.DEVICE].orEmpty().isNotEmpty()) add(BackupPart.DEVICE)
    }
    val sections = remember(document) { viewModel.sections.filter { it.id in header.sections } }
    val historyOff = viewModel.isSignedIn
    var chosen by remember(document) {
        mutableStateOf(available.toSet() - BackupPart.DEVICE - setOfNotNull(BackupPart.HISTORY.takeIf { historyOff }))
    }
    var chosenSections by remember(document) { mutableStateOf(sections.map { it.id }.toSet()) }
    val thisModel = remember { android.os.Build.MODEL.orEmpty() }
    val first = remember { FocusRequester() }
    NuvioDialog(
        onDismiss = viewModel::dismissDialog,
        title = stringResource(R.string.backup_restore_title),
        subtitle = stringResource(
            R.string.backup_restore_from,
            dateTime(context, header.createdAtMs),
            header.device.model.ifBlank { header.device.manufacturer }
        ),
        width = 620.dp
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val focusSectionFirst = available.none { it != BackupPart.DEVICE }
            val sectionRows: @Composable () -> Unit = {
                sections.forEachIndexed { index, section ->
                    SettingsToggleRow(
                        title = stringResource(section.titleRes),
                        subtitle = stringResource(
                            if (header.sections[section.id] == true) section.subtitleWithSecretsRes else section.subtitleRes
                        ),
                        checked = section.id in chosenSections,
                        onToggle = {
                            chosenSections = if (section.id in chosenSections) chosenSections - section.id else chosenSections + section.id
                        },
                        modifier = if (focusSectionFirst && index == 0) Modifier.focusRequester(first) else Modifier
                    )
                }
            }
            available.forEachIndexed { index, part ->
                if (part == BackupPart.DEVICE) sectionRows()
                val subtitle = when (part) {
                    BackupPart.PROFILES -> stringResource(R.string.backup_part_profiles_sub)
                    BackupPart.SETTINGS -> stringResource(R.string.backup_part_settings_sub)
                    BackupPart.SECRETS -> stringResource(R.string.backup_part_secrets_needs_pin)
                    BackupPart.HISTORY -> stringResource(
                        if (historyOff) R.string.backup_part_history_signed_in else R.string.backup_part_history_sub
                    )
                    BackupPart.DEVICE -> if (header.device.model == thisModel) {
                        stringResource(R.string.backup_part_device_same, header.device.model)
                    } else {
                        stringResource(R.string.backup_part_device_other, header.device.model, thisModel)
                    }
                }
                SettingsToggleRow(
                    title = stringResource(partTitle(part)),
                    subtitle = subtitle,
                    checked = part in chosen,
                    onToggle = { chosen = if (part in chosen) chosen - part else chosen + part },
                    enabled = part != BackupPart.HISTORY || !historyOff,
                    modifier = if (index == 0 && (!focusSectionFirst || sections.isEmpty())) Modifier.focusRequester(first) else Modifier
                )
            }
            if (BackupPart.DEVICE !in available) sectionRows()
        }
        Text(
            text = stringResource(R.string.backup_restore_note),
            style = androidx.tv.material3.MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextSecondary
        )
        if (!viewModel.isSignedIn) {
            Text(
                text = stringResource(R.string.backup_restore_signin_note),
                style = androidx.tv.material3.MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary
            )
        }
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.action_cancel), viewModel::dismissDialog)
            SettingsDialogActionButton(
                stringResource(R.string.backup_restore_button),
                { viewModel.restore(document, chosen, chosenSections) },
                primary = true,
                enabled = chosen.isNotEmpty() || chosenSections.isNotEmpty()
            )
        }
    }
    LaunchedEffect(document) { runCatching { first.requestFocus() } }
}

/** Shown when a restore partly failed, before Arc restarts. */
@Composable
internal fun BackupPartialRestorePrompt(onDone: () -> Unit) {
    val focus = remember { FocusRequester() }
    NuvioDialog(
        onDismiss = onDone,
        title = stringResource(R.string.backup_title),
        subtitle = stringResource(R.string.backup_restore_partial)
    ) {
        SettingsDialogActionRow {
            SettingsDialogActionButton(
                stringResource(R.string.backup_done),
                onDone,
                primary = true,
                modifier = Modifier.focusRequester(focus)
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** Asked once after a restore done while signed out. */
@Composable
internal fun BackupSignInPrompt(onSignIn: () -> Unit, onNotNow: () -> Unit) {
    val focus = remember { FocusRequester() }
    NuvioDialog(
        onDismiss = onNotNow,
        title = stringResource(R.string.party_nuvio_signin),
        subtitle = stringResource(R.string.backup_signin_prompt_body)
    ) {
        SettingsDialogActionRow {
            SettingsDialogActionButton(stringResource(R.string.party_not_now), onNotNow)
            SettingsDialogActionButton(
                stringResource(R.string.auth_signin_title),
                onSignIn,
                primary = true,
                modifier = Modifier.focusRequester(focus)
            )
        }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

private fun partTitle(part: BackupPart): Int = when (part) {
    BackupPart.PROFILES -> R.string.backup_part_profiles
    BackupPart.SETTINGS -> R.string.backup_part_settings
    BackupPart.SECRETS -> R.string.backup_part_secrets
    BackupPart.HISTORY -> R.string.backup_part_history
    BackupPart.DEVICE -> R.string.backup_part_device
}

internal fun dateTime(context: android.content.Context, ms: Long): String {
    val date = Date(ms)
    return "${DateFormat.getMediumDateFormat(context).format(date)}, ${DateFormat.getTimeFormat(context).format(date)}"
}

/** Arc's own PIN screen and pad, for a backup PIN of 6 to 10 digits. */
@Composable
private fun BackupPinOverlay(
    step: BackupPinStep,
    busy: Boolean,
    errorMessage: String?,
    onClearError: () -> Unit,
    onSubmit: (String) -> Unit,
    onSkip: () -> Unit
) {
    var pin by remember(step) { mutableStateOf("") }
    val focusRequester = remember(step) { FocusRequester() }
    val cursorAlpha by rememberInfiniteTransition(label = "backupPinCursor").animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(520), repeatMode = RepeatMode.Reverse),
        label = "backupPinCursorAlpha"
    )
    val heading = stringResource(
        when (step) {
            is BackupPinStep.OnlineSave -> if (step.first == null) R.string.backup_pin_create_heading else R.string.backup_pin_confirm_heading
            is BackupPinStep.DeviceSave -> if (step.first == null) R.string.backup_pin_create_heading else R.string.backup_pin_confirm_heading
            is BackupPinStep.DriveConnect -> if (step.first == null) R.string.backup_pin_create_heading else R.string.backup_pin_confirm_heading
            BackupPinStep.Create -> R.string.backup_pin_create_heading
            is BackupPinStep.Confirm -> R.string.backup_pin_confirm_heading
            is BackupPinStep.PortableExport -> if (step.first == null) {
                R.string.backup_pin_create_heading
            } else R.string.backup_pin_confirm_heading
            is BackupPinStep.Restore, is BackupPinStep.PortableImport, is BackupPinStep.OnlineRestore,
            is BackupPinStep.DeviceRestore -> R.string.backup_pin_restore_heading
        }
    )
    val support = when {
        !errorMessage.isNullOrEmpty() -> errorMessage
        busy -> stringResource(R.string.backup_pin_checking)
        step is BackupPinStep.OnlineSave -> stringResource(if (step.first == null) R.string.backup_online_pin_create else R.string.backup_pin_confirm_support)
        step is BackupPinStep.OnlineRestore || step is BackupPinStep.DeviceRestore -> stringResource(R.string.backup_online_pin_open)
        step is BackupPinStep.DeviceSave -> stringResource(if(step.first==null) R.string.backup_online_pin_create else R.string.backup_pin_confirm_support)
        step is BackupPinStep.DriveConnect -> stringResource(if (step.first == null) R.string.backup_portable_pin_create else R.string.backup_pin_confirm_support)
        step is BackupPinStep.PortableImport -> stringResource(R.string.backup_portable_pin_open)
        step is BackupPinStep.PortableExport && step.first == null -> stringResource(R.string.backup_portable_pin_create)
        step is BackupPinStep.PortableExport -> stringResource(R.string.backup_pin_confirm_support)
        step is BackupPinStep.Restore -> stringResource(R.string.backup_pin_restore_support)
        step is BackupPinStep.Confirm -> stringResource(R.string.backup_pin_confirm_support)
        else -> stringResource(R.string.backup_pin_create_support)
    }
    val backHint = stringResource(
        when (step) {
            is BackupPinStep.PortableExport, is BackupPinStep.PortableImport,
            is BackupPinStep.OnlineSave, is BackupPinStep.OnlineRestore,
            is BackupPinStep.DeviceSave, is BackupPinStep.DeviceRestore,
            is BackupPinStep.DriveConnect -> R.string.action_cancel
            is BackupPinStep.Restore -> R.string.backup_pin_restore_back
            else -> R.string.backup_pin_create_back
        }
    )
    val boxes = (pin.length + 1).coerceIn(BackupCrypto.MIN_PIN_LENGTH, BackupCrypto.MAX_PIN_LENGTH)
    val minimum = when (step) {
        is BackupPinStep.OnlineSave, is BackupPinStep.OnlineRestore,
        is BackupPinStep.DeviceSave, is BackupPinStep.DeviceRestore -> PortableBackupEnvelope.MIN_ONLINE_PIN_LENGTH
        is BackupPinStep.PortableExport, is BackupPinStep.PortableImport,
        is BackupPinStep.DriveConnect -> PortableBackupEnvelope.MIN_PIN_LENGTH
        else -> BackupCrypto.MIN_PIN_LENGTH
    }
    val canFinish = BackupCrypto.isValidPin(pin) && pin.length >= minimum && !busy

    fun finish() {
        if (!canFinish) return
        val submitted = pin
        pin = ""
        onSubmit(submitted)
    }

    LaunchedEffect(step) {
        repeat(2) { androidx.compose.runtime.withFrameNanos { } }
        runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(errorMessage) { if (!errorMessage.isNullOrEmpty()) pin = "" }

    Dialog(
        onDismissRequest = onSkip,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        BackHandler(onBack = onSkip)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NuvioTheme.colors.Background)
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (native.action != AndroidKeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                    when (native.keyCode) {
                        AndroidKeyEvent.KEYCODE_DEL, AndroidKeyEvent.KEYCODE_CLEAR -> {
                            if (!busy && pin.isNotEmpty()) {
                                pin = pin.dropLast(1)
                                onClearError()
                            }
                            true
                        }
                        AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (canFinish) { finish(); true } else false
                        }
                        else -> {
                            val digit = digitOf(native.keyCode)
                            if (digit != null && !busy && pin.length < BackupCrypto.MAX_PIN_LENGTH) {
                                pin += digit
                                onClearError()
                                true
                            } else false
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = NuvioTheme.spacing.huge),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xl),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BoxWithConstraints(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val gap = 10.dp
                    val boxSize = min(90.dp, (maxWidth - gap * (boxes - 1)) / boxes)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = heading,
                            color = NuvioTheme.colors.TextPrimary,
                            fontSize = 42.sp,
                            lineHeight = 48.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(42.dp))
                        ProfilePinBoxes(
                            value = pin,
                            isWorking = busy,
                            isErrorState = !errorMessage.isNullOrEmpty(),
                            isInputFocused = true,
                            cursorAlpha = cursorAlpha,
                            compactMode = true,
                            length = boxes,
                            boxSizeOverride = boxSize
                        )
                        Spacer(modifier = Modifier.height(26.dp))
                        Text(
                            text = support,
                            modifier = Modifier.widthIn(max = 720.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            color = if (!errorMessage.isNullOrEmpty()) NuvioTheme.colors.Error else NuvioTheme.colors.TextSecondary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            lineHeight = 24.sp
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = backHint,
                            color = NuvioTheme.colors.TextTertiary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                PinPad(
                    enabled = !busy,
                    onKey = { key ->
                        pin = pinAfterKey(pin, key, BackupCrypto.MAX_PIN_LENGTH)
                        onClearError()
                    },
                    startFocus = focusRequester,
                    doneLabel = stringResource(R.string.backup_done),
                    onDone = ::finish,
                    doneEnabled = canFinish
                )
            }
        }
    }
}

private fun digitOf(keyCode: Int): Char? = when (keyCode) {
    in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> '0' + (keyCode - AndroidKeyEvent.KEYCODE_0)
    in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> '0' + (keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0)
    else -> null
}
