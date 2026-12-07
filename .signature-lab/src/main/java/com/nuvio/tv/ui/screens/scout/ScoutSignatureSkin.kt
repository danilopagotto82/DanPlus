package com.nuvio.tv.ui.screens.scout

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Theme colors supplied by the existing DanPlus appearance owner; no new preference or store. */
@Immutable
internal data class ScoutSignaturePalette(
    val surface: Color,
    val outline: Color
)

/**
 * Signature styling over the already approved frame. The caller owns all states and callbacks.
 * Only render Signature on the supported ordinary recommendation route; special screens and
 * disabled/compact states keep the original presentation. No new semantics or focusable containers.
 * The hero slot draws the real artwork and existing hero actions; never launch a second trailer.
 * Title slots use the existing localization, typography, and long-text policy.
 * Content in the session and shelf is bounded by the existing frame. Measure actual controls
 * and choose original fallback if the real screen cannot fit its accessible focus targets.
 */
@Composable
internal fun ScoutSignatureSkin(
    enabled: Boolean,
    ordinaryRecommendationRoute: Boolean,
    palette: ScoutSignaturePalette,
    original: @Composable () -> Unit,
    pageTitle: @Composable ColumnScope.() -> Unit,
    headerActions: @Composable RowScope.() -> Unit,
    hero: @Composable BoxScope.() -> Unit,
    sessionTitle: @Composable () -> Unit,
    sessionControls: @Composable ColumnScope.() -> Unit,
    alternativesTitle: @Composable RowScope.() -> Unit,
    alternatives: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    ScoutSignatureFrame(
        enabled = enabled && ordinaryRecommendationRoute,
        original = original,
        header = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), content = pageTitle)
                headerActions()
            }
        },
        hero = {
            Box(
                Modifier.fillMaxSize().clip(shape)
                    .background(palette.surface).border(1.dp, palette.outline, shape),
                content = hero
            )
        },
        session = {
            Column(
                Modifier.fillMaxSize().clip(shape)
                    .background(palette.surface).border(1.dp, palette.outline, shape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                sessionTitle()
                sessionControls()
            }
        },
        alternatives = {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    content = alternativesTitle)
                Box(Modifier.weight(1f).fillMaxWidth(), content = alternatives)
            }
        },
        modifier = modifier
    )
}
