package com.nuvio.tv.ui.v2.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import com.nuvio.tv.ui.components.DeviceSystemClock
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.v2.appearance.LocalV2Appearance
import com.nuvio.tv.ui.v2.components.V2Wordmark
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.Text
import com.nuvio.tv.DrawerItem
import com.nuvio.tv.LocalContentFocusRequester
import com.nuvio.tv.LocalSidebarExpanded
import com.nuvio.tv.ui.v2.components.AvatarModel
import com.nuvio.tv.ui.v2.components.NuvioAvatar

val LocalV2TopChrome = staticCompositionLocalOf { false }
internal val LocalV2HomeContentInset = staticCompositionLocalOf { 0.dp }
private val TopChromeInset = 54.dp

/** Paint a destination's backdrop through the navigation inset without moving its controls. */
@Composable
internal fun Modifier.behindTopNavigation(): Modifier {
    if (!LocalV2TopChrome.current || LocalV2HomeContentInset.current > 0.dp) return this
    return layout { measurable, constraints ->
        if (!constraints.hasBoundedHeight) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
        }
        val inset = TopChromeInset.roundToPx()
        val artwork = measurable.measure(constraints.copy(
            minHeight = constraints.minHeight + inset,
            maxHeight = constraints.maxHeight + inset
        ))
        layout(artwork.width, artwork.height - inset) { artwork.placeRelative(0, -inset) }
    }
}

/** Alternative chrome around the same navigation controller and destination graph. */
@Composable
@OptIn(ExperimentalTvMaterial3Api::class)
fun V2TopNavigation(
    navigationContent: @Composable (Boolean) -> Unit,
    currentRoute: String?,
    rootRoutes: Set<String>,
    items: List<DrawerItem>,
    selectedRoute: String?,
    profile: AvatarModel?,
    onNavigate: (String) -> Unit,
    onSwitchProfile: () -> Unit,
    onExit: () -> Unit
) {
    val visible = currentRoute in rootRoutes
    // Home paints into the actual window; its foreground lists own the top inset.
    val homeOverlay = visible && currentRoute == Screen.Home.route
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val contentFocus = remember { FocusRequester() }
    val settings = items.firstOrNull { it.route == Screen.Settings.route }
    val menuItems = remember(items) { items.filterNot { it.route == Screen.Settings.route } }
    val routes = items.map { it.route }
    val routeFocus = remember(routes) { routes.associateWith { FocusRequester() } }
    val menuState = rememberLazyListState()
    var lastRoute by remember { mutableStateOf(selectedRoute) }
    var navFocused by remember { mutableStateOf(false) }
    var returnToContent by remember { mutableStateOf(false) }
    var requestedRoute by remember { mutableStateOf<String?>(null) }
    val entryRoute = lastRoute?.takeIf(routeFocus::containsKey)
        ?: selectedRoute?.takeIf(routeFocus::containsKey) ?: routes.firstOrNull()

    // Destination BackHandlers are composed later and retain priority for sheets/settings.
    BackHandler(enabled = visible) {
        if (navFocused) onExit() else requestedRoute = entryRoute
    }
    LaunchedEffect(requestedRoute, menuItems, visible) {
        val route = requestedRoute ?: return@LaunchedEffect
        if (visible) {
            val index = menuItems.indexOfFirst { it.route == route }
            if (index >= 0 && menuState.layoutInfo.visibleItemsInfo.none { it.key == route }) {
                menuState.scrollToItem(index)
            }
            repeat(6) {
                withFrameNanos { }
                if (runCatching { routeFocus[route]?.requestFocus() == true }.getOrDefault(false)) {
                    requestedRoute = null
                    return@LaunchedEffect
                }
            }
        }
        requestedRoute = null
    }
    LaunchedEffect(returnToContent, currentRoute) {
        if (returnToContent) {
            repeat(6) {
                withFrameNanos { }
                if (runCatching { contentFocus.requestFocus() }.getOrDefault(false)) {
                    returnToContent = false
                    return@LaunchedEffect
                }
            }
            returnToContent = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(top = if (visible && !homeOverlay) TopChromeInset else 0.dp)
            .focusRequester(contentFocus).focusRestorer()
            .focusProperties {
                this.onExit = {
                    if (visible && requestedFocusDirection == FocusDirection.Up && entryRoute != null) {
                        requestedRoute = entryRoute
                        cancelFocusChange()
                    }
                }
            }.focusGroup()) {
            CompositionLocalProvider(LocalContentFocusRequester provides contentFocus,
                LocalSidebarExpanded provides navFocused,
                LocalV2TopChrome provides visible,
                LocalV2HomeContentInset provides if (homeOverlay) TopChromeInset else 0.dp) {
                navigationContent(true)
            }
        }
        if (visible) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(84.dp).background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .68f),
                    .56f to Color.Black.copy(alpha = .60f),
                    1f to Color.Transparent
                )
            ))
            val transparency = LocalV2Appearance.current?.glassTransparencyPercent ?: 60
            val centerAlpha = signatureGlassAlpha(transparency)
            val capsule = RoundedCornerShape(50)
            val settingsFocus = settings?.let { routeFocus[it.route] }
            val avatarFocus = remember { FocusRequester() }
            val lastMenuRoute = menuItems.lastOrNull()?.route
            val towardMenu = if (rtl) Key.DirectionRight else Key.DirectionLeft
            val returnToMenu = Modifier.onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown || event.key != towardMenu || lastMenuRoute == null) false
                else {
                    requestedRoute = lastMenuRoute
                    true
                }
            }
            val activate: (String) -> Unit = { route ->
                onNavigate(route)
                returnToContent = true
            }
            Row(
                modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 36.dp, vertical = 8.dp)
                    .fillMaxWidth().onFocusChanged { navFocused = it.hasFocus }.focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                V2Wordmark(modifier = Modifier.width(100.dp).height(30.dp))
                LazyRow(
                    state = menuState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                ) {
                    items(menuItems, key = { it.route }) { item ->
                        SignatureRouteButton(
                            item = item,
                            selected = item.route == selectedRoute,
                            modifier = Modifier.focusRequester(routeFocus.getValue(item.route)).focusProperties {
                                down = contentFocus
                                if (item == menuItems.lastOrNull()) {
                                    val next = settingsFocus ?: if (profile != null) avatarFocus else FocusRequester.Default
                                    if (rtl) left = next else right = next
                                }
                            },
                            onFocused = { lastRoute = item.route },
                            onClick = { activate(item.route) }
                        )
                    }
                }
                DeviceSystemClock(onArtwork = true)
                if (settings != null || profile != null) {
                    val controlAlpha = centerAlpha * .10f
                    Row(
                        modifier = Modifier.background(Color.Black.copy(alpha = controlAlpha), capsule)
                            .border(1.dp, Color.White.copy(alpha = controlAlpha * .25f), capsule)
                            .padding(horizontal = 3.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (settings != null && settingsFocus != null) {
                            SignatureRouteButton(
                                item = settings,
                                selected = settings.route == selectedRoute,
                                modifier = returnToMenu.focusRequester(settingsFocus).focusProperties {
                                    down = contentFocus
                                    if (profile != null) {
                                        if (rtl) left = avatarFocus else right = avatarFocus
                                    }
                                },
                                onFocused = { lastRoute = settings.route },
                                onClick = { activate(settings.route) },
                                compact = true
                            )
                        }
                        if (profile != null) {
                            var focused by remember { mutableStateOf(false) }
                            Button(
                                onClick = onSwitchProfile,
                                modifier = (if (settingsFocus == null) returnToMenu else Modifier)
                                    .then(com.nuvio.tv.ui.screens.settings.avatarMenu(onSwitchProfile))
                                    .focusRequester(avatarFocus).focusProperties {
                                    down = contentFocus
                                    if (settingsFocus != null) {
                                        if (rtl) right = settingsFocus else left = settingsFocus
                                    }
                                }.onFocusChanged { focused = it.isFocused }
                                    .border(1.dp, Color.White.copy(alpha = if (focused) .55f else 0f), capsule),
                                shape = ButtonDefaults.shape(capsule),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                scale = ButtonDefaults.scale(focusedScale = 1f),
                                colors = signatureButtonColors(false)
                            ) {
                                NuvioAvatar(profile, 26.dp, description = profile.name)
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun signatureGlassAlpha(transparencyPercent: Int): Float =
    (100 - transparencyPercent.coerceIn(0, 100)) / 100f

@Composable
@OptIn(ExperimentalTvMaterial3Api::class)
private fun SignatureRouteButton(
    item: DrawerItem,
    selected: Boolean,
    modifier: Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    compact: Boolean = false
) {
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    Button(
        onClick = onClick,
        modifier = modifier.height(32.dp).onFocusChanged {
            focused = it.isFocused
            if (focused) onFocused()
        }.border(1.dp, Color.White.copy(alpha = if (focused) .65f else if (selected) .18f else 0f), shape)
            .semantics { this.selected = selected },
        shape = ButtonDefaults.shape(shape),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 7.dp, vertical = 2.dp),
        colors = signatureButtonColors(selected)
    ) {
        when {
            item.icon != null -> androidx.tv.material3.Icon(item.icon, if (compact) item.label else null, Modifier.size(15.dp))
            item.iconRes != null -> androidx.tv.material3.Icon(
                com.nuvio.tv.ui.util.rememberRawSvgPainter(item.iconRes, 15.dp),
                if (compact) item.label else null, Modifier.size(15.dp)
            )
        }
        if (!compact || (item.icon == null && item.iconRes == null)) {
            if (item.icon != null || item.iconRes != null) Spacer(Modifier.width(5.dp))
            Text(
                item.label, modifier = Modifier.widthIn(max = 128.dp),
                style = androidx.tv.material3.MaterialTheme.typography.labelMedium.copy(
                    shadow = Shadow(Color.Black.copy(alpha = .9f), Offset(0f, 1f), 3f)
                ),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
@OptIn(ExperimentalTvMaterial3Api::class)
private fun signatureButtonColors(selected: Boolean) = ButtonDefaults.colors(
    containerColor = if (selected) Color.Black.copy(alpha = .36f) else Color.Transparent,
    focusedContainerColor = Color.Black.copy(alpha = .60f),
    contentColor = Color.White,
    focusedContentColor = Color.White
)
