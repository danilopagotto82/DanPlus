package com.nuvio.tv.ui.screens.scout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Candidate presentation-only frame. NOT wired or compiled in DanPlus Android.
 * Call inside the existing ScoutScreen, after sidebar/overscan handling.
 * All state, data, access controls, focus identity, events and modal routing remain owned
 * by the existing ScoutScreen/ViewModel and existing components. No new recommendation
 * engine, trailer controller, persistence, profile or theme catalogue.
 * The caller supplies the original presentation for disabled/compact fallback.
 * Do not toggle while a dialog/playback/focus restoration is pending.
 * The size thresholds and proportions are candidates, to be measured on actual TV devices.
 */
@Composable
internal fun ScoutSignatureFrame(
    enabled: Boolean,
    original: @Composable () -> Unit,
    header: @Composable () -> Unit,
    hero: @Composable BoxScope.() -> Unit,
    session: @Composable BoxScope.() -> Unit,
    alternatives: @Composable BoxScope.() -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        if (!enabled || maxWidth < 820.dp || maxHeight < 440.dp) {
            original()
        } else {
            val shelfHeight = (maxHeight * .25f).coerceIn(112.dp, 180.dp)
            val gap = 12.dp
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(gap)
            ) {
                header()
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    Box(Modifier.weight(1.64f).fillMaxHeight(), content = hero)
                    Box(Modifier.weight(1f).fillMaxHeight(), content = session)
                }
                Box(Modifier.fillMaxWidth().height(shelfHeight), content = alternatives)
            }
        }
    }
}
