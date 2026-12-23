@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.backup.PortableKey
import com.nuvio.tv.core.backup.VisualShareGroup
import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import com.nuvio.tv.ui.screens.settings.SettingsToggleRow
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
internal fun PortableKey.label(): String = when (this) {
    PortableKey.TORBOX -> "TorBox"
    PortableKey.PREMIUMIZE -> "Premiumize"
    PortableKey.ALLDEBRID -> "AllDebrid"
    PortableKey.REAL_DEBRID -> stringResource(R.string.profile_keys_real_debrid)
    PortableKey.MDBLIST -> "MDBList API"
    PortableKey.ANISKIP -> "AniSkip"
    PortableKey.SEEKR -> "Seekr"
    PortableKey.TMDB -> "TMDB"
    PortableKey.WETRAKR_CLIENT -> stringResource(R.string.profile_keys_wetrakr)
    PortableKey.GEMINI -> stringResource(R.string.profile_keys_ask_service, "Gemini")
    PortableKey.GROQ -> stringResource(R.string.profile_keys_ask_service, "Groq")
    PortableKey.CHATGPT -> stringResource(R.string.profile_keys_ask_service, "ChatGPT")
    PortableKey.CLAUDE -> stringResource(R.string.profile_keys_ask_service, "Claude")
}

internal fun shareSelectionReady(
    source: UserProfile,
    profiles: List<UserProfile>,
    targets: Set<UserProfile>,
    keys: Set<PortableKey>,
    visuals: Set<VisualShareGroup>,
    busy: Boolean
): Boolean = !busy && source in profiles && source.serverProfileId != null &&
    targets.isNotEmpty() && targets.all { it.id != source.id && it.serverProfileId != null && it in profiles } &&
    (keys.isNotEmpty() || visuals.isNotEmpty()) && keys.all { it.transferable && !it.global }

// Entry-point eligibility mirrors the existing authenticated share flow.
internal fun profileTransferCanSend(source: UserProfile, profiles: List<UserProfile>, signedIn: Boolean): Boolean =
    signedIn && source.serverProfileId != null &&
        profiles.any { it.id == source.id && it.serverProfileId == source.serverProfileId } &&
        profiles.any { it.id != source.id && it.serverProfileId != null }

@Composable
internal fun ProfileTransferHubDialog(
    profile: UserProfile,
    avatarUrls: Map<String, String>,
    canSend: Boolean,
    onDismiss: () -> Unit,
    onReceive: () -> Unit,
    onSend: () -> Unit
) {
    val receiveFocus = remember(profile.id) { FocusRequester() }
    LaunchedEffect(profile.id) {
        repeat(2) { withFrameNanos { } }
        runCatching { receiveFocus.requestFocus() }
    }
    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.profile_transfer_title),
        subtitle = stringResource(R.string.profile_transfer_subtitle),
        width = 560.dp,
        contentSpacing = 12.dp,
        solidWithoutBlur = true,
        cinematicPageSurface = true
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TransferProfileAvatar(profile, avatarUrls, false)
            Text(profile.copySourceLabel(), style = MaterialTheme.typography.titleMedium,
                color = NuvioTheme.colors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ProfileTransferChoice(
            title = stringResource(R.string.profile_transfer_receive),
            subtitle = stringResource(R.string.profile_transfer_receive_desc),
            modifier = Modifier.focusRequester(receiveFocus),
            leading = { Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(28.dp)) },
            onClick = onReceive
        )
        ProfileTransferChoice(
            title = stringResource(R.string.profile_transfer_send),
            subtitle = stringResource(if (canSend) R.string.profile_transfer_send_desc else R.string.profile_transfer_send_unavailable),
            enabled = canSend,
            leading = { Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(28.dp)) },
            onClick = onSend
        )
        SourceProfileButton(stringResource(R.string.profile_cancel), false, premium = true, onClick = onDismiss)
    }
}

@Composable
private fun TransferProfileAvatar(profile: UserProfile, avatarUrls: Map<String, String>, selected: Boolean) {
    ProfileAvatarCircle(
        name = profile.name,
        colorHex = profile.avatarColorHex,
        size = 40.dp,
        isSelected = selected,
        avatarImageUrl = profile.avatarUrl?.takeIf { it.isNotBlank() } ?: profile.avatarId?.let(avatarUrls::get)
    )
}

@Composable
private fun ProfileTransferChoice(
    title: String,
    subtitle: String? = null,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leading: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = if (subtitle == null) 58.dp else 74.dp),
        shape = ButtonDefaults.shape(shape = RoundedCornerShape(14.dp)),
        colors = ButtonDefaults.colors(
            containerColor = if (selected) Color(0xFF26334B) else Color(0xFF121B33),
            contentColor = if (selected) Color(0xFFF3E5AB) else Color(0xFFF1F5F9),
            focusedContainerColor = Color(0xFFF3E5AB),
            focusedContentColor = Color(0xFF111827)
        )
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leading()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun ShareProfileKeysDialog(
    source: UserProfile,
    profiles: List<UserProfile>,
    busy: Boolean,
    avatarUrls: Map<String, String>,
    onDismiss: () -> Unit,
    onShare: (List<UserProfile>, Set<PortableKey>, Set<VisualShareGroup>, Boolean) -> Unit
) {
    val destinations = profiles.filter { it.id != source.id && it.serverProfileId != null }
    var targets by remember(source, destinations) { mutableStateOf(emptySet<UserProfile>()) }
    var keys by remember(source) { mutableStateOf(emptySet<PortableKey>()) }
    var visuals by remember(source) { mutableStateOf(emptySet<VisualShareGroup>()) }
    var confirmingReplacement by remember(source, destinations) { mutableStateOf(false) }
    val cancel = remember { FocusRequester() }
    LaunchedEffect(confirmingReplacement) {
        repeat(2) { withFrameNanos { } }
        runCatching { cancel.requestFocus() }
    }
    val ready = shareSelectionReady(source, profiles, targets, keys, visuals, busy)
    if (confirmingReplacement) {
        NuvioDialog(
            onDismiss = { confirmingReplacement = false },
            title = stringResource(R.string.profile_keys_replace),
            subtitle = stringResource(R.string.profile_keys_replace_confirm),
            solidWithoutBlur = true
        ) {
            SourceProfileButton(stringResource(R.string.profile_cancel), false,
                modifier = Modifier.focusRequester(cancel), onClick = { confirmingReplacement = false })
            SourceProfileButton(stringResource(R.string.profile_keys_replace), true, enabled = ready) {
                confirmingReplacement = false
                onShare(targets.toList(), keys, visuals, true)
            }
        }
        return
    }
    NuvioDialog(
        onDismiss = { if (!busy) onDismiss() },
        title = stringResource(R.string.profile_keys_title, source.name),
        subtitle = stringResource(R.string.profile_keys_global),
        width = 560.dp,
        solidWithoutBlur = true
    ) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            item("profiles") {
                Text(stringResource(R.string.dp401_profiles), style = MaterialTheme.typography.titleMedium)
            }
            items(destinations, key = { "target-${it.id}" }) { target ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TransferProfileAvatar(target, avatarUrls, target in targets)
                    SettingsToggleRow(title = target.copySourceLabel(), subtitle = null, checked = target in targets, onToggle = {
                        if (!busy) targets = if (target in targets) targets - target else targets + target
                    })
                }
            }
            item("options") {
                Text(stringResource(R.string.dp401_share), style = MaterialTheme.typography.titleMedium)
            }
            items(VisualShareGroup.entries, key = { "visual-${it.name}" }) { group ->
                SettingsToggleRow(
                    title = stringResource(if (group == VisualShareGroup.FUSION) R.string.danplus_share_fusion else R.string.danplus_share_poster),
                    subtitle = if (group == VisualShareGroup.POSTER) stringResource(R.string.danplus_share_poster_notice) else null,
                    checked = group in visuals,
                    onToggle = { if (!busy) visuals = if (group in visuals) visuals - group else visuals + group }
                )
            }
            items(PortableKey.entries.filter { it.transferable && !it.global }, key = { it.name }) { key ->
                SettingsToggleRow(title = key.label(), subtitle = null, checked = key in keys, onToggle = {
                    if (!busy) keys = if (key in keys) keys - key else keys + key
                })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SourceProfileButton(stringResource(R.string.profile_cancel), false,
                modifier = Modifier.weight(1f).focusRequester(cancel), enabled = !busy, onClick = onDismiss)
            SourceProfileButton(stringResource(if (busy) R.string.profile_copy_settings_copying else R.string.profile_keys_missing), true,
                modifier = Modifier.weight(1.4f), enabled = ready) { onShare(targets.toList(), keys, visuals, false) }
        }
        SourceProfileButton(stringResource(R.string.profile_keys_replace_option), false, enabled = ready) {
            confirmingReplacement = true
        }
    }
}

@Composable
internal fun ProfileSettingsSourceDialog(
    profiles: List<UserProfile>,
    selectedSourceProfileId: Int?,
    copyProviderCredentials: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (sourceProfileId: Int?, copyProviderCredentials: Boolean) -> Unit
) {
    var pendingSourceProfileId by remember(selectedSourceProfileId) {
        mutableStateOf(selectedSourceProfileId)
    }
    var pendingCopyProviderCredentials by remember(copyProviderCredentials) {
        mutableStateOf(copyProviderCredentials)
    }
    val focusRequester = remember { FocusRequester() }
    val selectedIndex = selectedSourceProfileId
        ?.let { selectedId -> profiles.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } }
        ?.plus(1)
        ?: 0
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex)

    LaunchedEffect(Unit) {
        repeat(2) { withFrameNanos { } }
        runCatching { focusRequester.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.profile_copy_settings_setup_title),
        subtitle = stringResource(R.string.profile_copy_settings_setup_subtitle),
        width = 520.dp,
        solidWithoutBlur = true
    ) {
        LazyColumn(
            contentPadding = PaddingValues(vertical = NuvioTheme.spacing.sm),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(
                    max = NuvioTheme.spacing.lg + NuvioTheme.sizes.buttons.defaultHeight * 2 +
                        NuvioTheme.spacing.sm
                ),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            item(key = "start_fresh") {
                SourceProfileButton(
                    text = stringResource(R.string.profile_copy_settings_start_fresh),
                    selected = pendingSourceProfileId == null,
                    modifier = if (selectedSourceProfileId == null) {
                        Modifier.focusRequester(focusRequester)
                    } else {
                        Modifier
                    },
                    onClick = {
                        pendingSourceProfileId = null
                        pendingCopyProviderCredentials = false
                    }
                )
            }
            items(profiles, key = UserProfile::id) { profile ->
                SourceProfileButton(
                    text = profile.copySourceLabel(),
                    selected = profile.id == pendingSourceProfileId,
                    modifier = if (profile.id == selectedSourceProfileId) {
                        Modifier.focusRequester(focusRequester)
                    } else {
                        Modifier
                    },
                    onClick = { pendingSourceProfileId = profile.id }
                )
            }
        }
        if (pendingSourceProfileId != null) {
            SourceProfileButton(
                text = if (pendingCopyProviderCredentials) {
                    stringResource(R.string.profile_copy_settings_credentials_on)
                } else {
                    stringResource(R.string.profile_copy_settings_credentials_off)
                },
                selected = pendingCopyProviderCredentials,
                onClick = {
                    pendingCopyProviderCredentials = !pendingCopyProviderCredentials
                }
            )
        }
        Text(
            text = stringResource(R.string.profile_copy_settings_exclusions),
            color = NuvioTheme.colors.TextTertiary,
            style = MaterialTheme.typography.bodySmall
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(
                NuvioTheme.components.dialog.actionSpacing
            )
        ) {
            SourceProfileButton(
                text = stringResource(R.string.profile_cancel),
                selected = false,
                modifier = Modifier.weight(1f),
                onClick = onDismiss
            )
            SourceProfileButton(
                text = stringResource(R.string.profile_copy_settings_apply),
                selected = true,
                modifier = Modifier.weight(1f),
                onClick = {
                    onConfirm(pendingSourceProfileId, pendingCopyProviderCredentials)
                }
            )
        }
    }
}

@Composable
internal fun CopyProfileSettingsDialog(
    profiles: List<UserProfile>,
    targetProfile: UserProfile,
    avatarUrls: Map<String, String>,
    isCopying: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onCopy: (sourceProfileId: Int, copyProviderCredentials: Boolean) -> Unit
) {
    val sourceProfiles = remember(profiles, targetProfile.id) {
        profiles.filterNot { it.id == targetProfile.id }
    }
    val defaultSourceId = remember(sourceProfiles, targetProfile.id) {
        sourceProfiles.firstOrNull { it.isPrimary }?.id ?: sourceProfiles.firstOrNull()?.id
    }
    var selectedSourceId by remember(sourceProfiles, targetProfile.id) {
        mutableStateOf(defaultSourceId)
    }
    var copyProviderCredentials by remember(targetProfile.id) { mutableStateOf(false) }
    val focusRequester = remember(targetProfile.id) { FocusRequester() }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = sourceProfiles.indexOfFirst { it.id == defaultSourceId }.coerceAtLeast(0)
    )

    LaunchedEffect(targetProfile.id) {
        repeat(2) { withFrameNanos { } }
        runCatching { focusRequester.requestFocus() }
    }

    NuvioDialog(
        onDismiss = { if (!isCopying) onDismiss() },
        title = stringResource(R.string.profile_copy_settings_title, targetProfile.name),
        subtitle = stringResource(R.string.profile_copy_settings_subtitle),
        width = 560.dp,
        solidWithoutBlur = true,
        cinematicPageSurface = true,
        contentSpacing = 12.dp
    ) {
        Text(
            text = stringResource(R.string.profile_copy_settings_from),
            color = NuvioTheme.colors.TextSecondary,
            fontWeight = FontWeight.SemiBold
        )
        LazyColumn(
            contentPadding = PaddingValues(vertical = NuvioTheme.spacing.sm),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(
                    max = 184.dp
                ),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            items(sourceProfiles, key = UserProfile::id) { profile ->
                ProfileTransferChoice(
                    title = profile.copySourceLabel(),
                    leading = { TransferProfileAvatar(profile, avatarUrls, profile.id == selectedSourceId) },
                    selected = profile.id == selectedSourceId,
                    enabled = !isCopying,
                    modifier = if (profile.id == defaultSourceId) {
                        Modifier.focusRequester(focusRequester)
                    } else {
                        Modifier
                    },
                    onClick = { selectedSourceId = profile.id }
                )
            }
        }
        SourceProfileButton(
            text = if (copyProviderCredentials) {
                stringResource(R.string.profile_copy_settings_credentials_on)
            } else {
                stringResource(R.string.profile_copy_settings_credentials_off)
            },
            selected = copyProviderCredentials,
            premium = true,
            enabled = !isCopying,
            onClick = { copyProviderCredentials = !copyProviderCredentials }
        )
        Text(
            text = stringResource(R.string.profile_copy_settings_details),
            color = NuvioTheme.colors.TextTertiary,
            style = MaterialTheme.typography.bodySmall
        )
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = NuvioTheme.colors.Error,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(
                NuvioTheme.components.dialog.actionSpacing
            )
        ) {
            SourceProfileButton(
                text = stringResource(R.string.profile_cancel),
                onClick = onDismiss,
                enabled = !isCopying,
                modifier = Modifier.weight(1f),
                selected = false,
                premium = true
            )
            SourceProfileButton(
                text = if (isCopying) {
                    stringResource(R.string.profile_copy_settings_copying)
                } else {
                    stringResource(R.string.profile_copy_settings_action)
                },
                onClick = {
                    selectedSourceId?.let { sourceProfileId ->
                        onCopy(sourceProfileId, copyProviderCredentials)
                    }
                },
                enabled = selectedSourceId != null && !isCopying,
                modifier = Modifier.weight(1f),
                selected = true,
                premium = true
            )
        }
    }
}

@Composable
private fun SourceProfileButton(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    premium: Boolean = false,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        colors = if (premium) ButtonDefaults.colors(
            containerColor = if (selected) Color(0xFF26334B) else Color(0xFF121B33),
            contentColor = if (selected) Color(0xFFF3E5AB) else Color(0xFFF1F5F9),
            focusedContainerColor = Color(0xFFF3E5AB),
            focusedContentColor = Color(0xFF111827)
        ) else ButtonDefaults.colors(
            containerColor = if (selected) {
                NuvioTheme.colors.Secondary
            } else {
                NuvioTheme.colors.BackgroundCard
            },
            contentColor = if (selected) {
                NuvioTheme.colors.OnSecondary
            } else {
                NuvioTheme.colors.TextPrimary
            },
            focusedContainerColor = if (selected) {
                NuvioTheme.colors.SecondaryVariant
            } else {
                NuvioTheme.colors.FocusBackground
            },
            focusedContentColor = if (selected) {
                NuvioTheme.colors.OnSecondaryVariant
            } else {
                NuvioTheme.colors.FocusContent
            }
        )
    ) {
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UserProfile.copySourceLabel(): String {
    return if (isPrimary) {
        stringResource(R.string.profile_copy_settings_primary_source, name)
    } else {
        name
    }
}
