@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.addon

import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.screens.settings.SettingsPageAtmosphere
import com.nuvio.tv.ui.screens.settings.SettingsStandaloneScaffold
import com.nuvio.tv.ui.screens.settings.SettingsToggleRow
import com.nuvio.tv.ui.screens.settings.settingsSubmenuSurface
import com.nuvio.tv.ui.screens.settings.isV2Settings
import com.nuvio.tv.ui.v2.components.NuvioActionPill
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.graphics.Color

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.ui.components.LoadingIndicator
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import kotlinx.coroutines.launch

@Composable
fun CatalogOrderScreen(
    viewModel: CatalogOrderViewModel = hiltViewModel(),
    onBackPress: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val draft by viewModel.orderDraft.collectAsState()
    val saving by viewModel.savingOrder.collectAsState()
    val failed by viewModel.orderFailed.collectAsState()
    val items = draft?.display(uiState.items, CatalogOrderItem::key) ?: uiState.items

    var grabbed by remember(uiState.owner, uiState.followAddonsOrder, uiState.items) { mutableStateOf<String?>(null) }
    BackHandler {
        if (!saving) {
            if (grabbed != null || draft != null) {
                grabbed = null
                viewModel.cancelOrder()
            } else onBackPress()
        }
    }

    SettingsPageAtmosphere()
    SettingsStandaloneScaffold(
        title = stringResource(R.string.catalog_order_title),
        subtitle = stringResource(R.string.catalog_order_subtitle)
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = NuvioTheme.spacing.xl),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            item {
                Text(
                    text = stringResource(R.string.catalog_order_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = NuvioTheme.colors.TextPrimary
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.catalog_order_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextSecondary
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))
                SettingsToggleRow(
                    title = stringResource(R.string.catalog_order_follow_addons),
                    subtitle = stringResource(R.string.catalog_order_follow_addons_desc),
                    checked = uiState.followAddonsOrder,
                    onToggle = {
                        if (!saving) {
                            grabbed = null
                            viewModel.cancelOrder()
                            viewModel.toggleFollowAddonsOrder(!uiState.followAddonsOrder)
                        }
                    }
                )
                if (draft != null && grabbed == null) {
                    com.nuvio.tv.ui.screens.settings.OrderDraftActions(
                        { grabbed = null; viewModel.saveOrder() }, { grabbed = null; viewModel.cancelOrder() }, !saving)
                }
                if (failed) Text(stringResource(R.string.e05_order_failed), color = NuvioTheme.colors.Error)
            }

            when {
                uiState.isLoading -> {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = NuvioTheme.spacing.xl),
                            contentAlignment = Alignment.Center
                        ) {
                            LoadingIndicator()
                        }
                    }
                }

                uiState.items.isEmpty() -> {
                    item {
                        Text(
                            text = stringResource(R.string.catalog_order_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = NuvioTheme.colors.TextSecondary
                        )
                    }
                }

                else -> {
                    itemsIndexed(
                        items = items,
                        key = { _, item -> item.key }
                    ) { index, item ->
                        CatalogOrderCard(
                            item = item.copy(
                                canMoveUp = !saving && (grabbed == null || grabbed == item.key) && index > 0 && (!uiState.followAddonsOrder || item.key.startsWith("collection_")),
                                canMoveDown = !saving && (grabbed == null || grabbed == item.key) && index < items.lastIndex && (!uiState.followAddonsOrder || item.key.startsWith("collection_"))
                            ),
                            onMoveUp = {
                                if (!saving && (grabbed == null || grabbed == item.key)) {
                                    viewModel.moveUp(item.key)
                                    scope.launch {
                                        listState.animateScrollToItem((index - 1).coerceAtLeast(0))
                                    }
                                }
                            },
                            onMoveDown = {
                                if (!saving && (grabbed == null || grabbed == item.key)) {
                                    viewModel.moveDown(item.key)
                                    scope.launch {
                                        listState.animateScrollToItem(
                                            (index + 1).coerceAtMost(items.lastIndex)
                                        )
                                    }
                                }
                            },
                            grabbed = grabbed == item.key,
                            canGrab = !saving && uiState.owner != null && (grabbed == null || grabbed == item.key) &&
                                (!uiState.followAddonsOrder || item.key.startsWith("collection_")),
                            onGrab = {
                                if (grabbed == item.key) {
                                    grabbed = null
                                    viewModel.saveOrder()
                                } else if (grabbed == null) grabbed = item.key
                            },
                            onToggleEnabled = { if (!saving && grabbed == null && draft == null) viewModel.toggleCatalogEnabled(item.disableKey) },
                            canToggle = !saving && grabbed == null && draft == null
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogOrderCard(
    item: CatalogOrderItem,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    grabbed: Boolean,
    canGrab: Boolean,
    onGrab: () -> Unit,
    onToggleEnabled: () -> Unit,
    canToggle: Boolean
) {
    Card(
        modifier = Modifier.fillMaxWidth().settingsSubmenuSurface().then(if (grabbed)
            Modifier.border(2.dp, Color(0xFFD4AF37), RoundedCornerShape(NuvioTheme.radii.md)) else Modifier),
        colors = CardDefaults.cardColors(containerColor = if (isV2Settings()) Color.Transparent else NuvioTheme.colors.BackgroundCard),
        shape = RoundedCornerShape(NuvioTheme.radii.md)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CatalogOrderButton(onClick = onToggleEnabled, enabled = canToggle) {
                Icon(if (item.isDisabled) Icons.Default.VisibilityOff else Icons.Default.CheckCircle,
                    contentDescription = stringResource(if (item.isDisabled) R.string.catalog_order_enable else R.string.catalog_order_disable),
                    tint = if (item.isDisabled) NuvioTheme.colors.TextSecondary else Color(0xFF75C99A))
                Text(if (item.isDisabled) stringResource(R.string.catalog_order_enable) else stringResource(R.string.catalog_order_disable))
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (ServerCatalog.isServerKey(item.key)) {
                        item.catalogName
                    } else {
                        "${item.catalogName} - ${item.typeLabel.toDisplayTypeLabel()}"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (item.isDisabled) NuvioTheme.colors.TextSecondary else NuvioTheme.colors.TextPrimary
                )
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                Text(
                    text = item.addonName,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary
                )
                if (item.isDisabled) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    Text(
                        text = stringResource(R.string.catalog_order_disabled_on_home),
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.Error
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CatalogOrderButton(
                    onClick = onMoveUp,
                    enabled = item.canMoveUp && !grabbed,

                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowUpward,
                        contentDescription = stringResource(R.string.cd_move_up)
                    )
                }

                CatalogOrderButton(
                    onClick = onMoveDown,
                    enabled = item.canMoveDown && !grabbed,

                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowDownward,
                        contentDescription = stringResource(R.string.cd_move_down)
                    )
                }

                Button(
                    onClick = onGrab,
                    enabled = canGrab,
                    modifier = Modifier.onPreviewKeyEvent { event ->
                        if (!grabbed || event.key !in listOf(Key.DirectionUp, Key.DirectionDown)) false
                        else {
                            if (event.type == KeyEventType.KeyDown) {
                                if (event.key == Key.DirectionUp && item.canMoveUp) onMoveUp()
                                if (event.key == Key.DirectionDown && item.canMoveDown) onMoveDown()
                            }
                            true
                        }
                    }
                ) {
                    Text(if (grabbed) "OK: soltar" else "OK: mover",
                        color = if (grabbed) Color(0xFFD4AF37) else NuvioTheme.colors.TextPrimary)
                }
            }
        }
    }
}

private fun String.toDisplayTypeLabel(): String {
    return com.nuvio.tv.ui.util.formatAddonTypeLabel(this)
}

@Composable
private fun CatalogOrderButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit
) {
    if (isV2Settings()) {
        NuvioActionPill(onClick = onClick, enabled = enabled, content = content)
    } else {
        Button(onClick = onClick, enabled = enabled,
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextSecondary,
                focusedContainerColor = NuvioTheme.colors.FocusBackground,
                focusedContentColor = NuvioTheme.colors.TextPrimary
            ), content = content)
    }
}
