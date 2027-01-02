package com.nuvio.tv.ui.screens.detail

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay

internal enum class DetailFeedbackAction(
    val icon: ImageVector,
    val color: Color,
    val label: String
) {
    WATCHED(
        icon = Icons.Default.Visibility,
        color = Color(0xFF10B981),
        label = "Marcado como assistido"
    ),
    INDICATED(
        icon = Icons.Default.Send,
        color = Color(0xFF38BDF8),
        label = "Indicação enviada"
    ),
    BOOKMARKED(
        icon = Icons.Default.Bookmark,
        color = Color(0xFFF59E0B),
        label = "Salvo na lista"
    ),
    LOVED(
        icon = Icons.Default.Favorite,
        color = Color(0xFFFB7185),
        label = "Amei"
    )
}

/**
 * Overlay leve único de feedback visual (VIS-02 a VIS-04) usando apenas scale/alpha em GPU
 * (graphicsLayer), sem blur em tempo real para manter fluidez na Shield e no Fire TV.
 */
@Composable
internal fun DetailActionFeedbackOverlay(
    action: DetailFeedbackAction?,
    triggerToken: Int,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (action == null || triggerToken <= 0) return

    val scale = remember(triggerToken) { Animatable(0.72f) }
    val alpha = remember(triggerToken) { Animatable(0f) }

    LaunchedEffect(action, triggerToken) {
        alpha.animateTo(1f, animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing))
        scale.animateTo(1.18f, animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
        if (action == DetailFeedbackAction.WATCHED) {
            alpha.animateTo(0.32f, animationSpec = tween(durationMillis = 90))
            alpha.animateTo(1f, animationSpec = tween(durationMillis = 90))
        }
        scale.animateTo(1.0f, animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing))
        delay(120L)
        alpha.animateTo(0f, animationSpec = tween(durationMillis = 160))
        onFinished()
    }

    Popup(
        alignment = Alignment.Center,
        properties = PopupProperties(focusable = false)
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha.value }
                .background(Color(0xB3050912)),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(88.dp)
                        .graphicsLayer {
                            scaleX = scale.value
                            scaleY = scale.value
                        }
                        .background(Color(0xE60F172A), CircleShape)
                        .border(2.dp, action.color, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = action.icon,
                        contentDescription = action.label,
                        tint = action.color,
                        modifier = Modifier.size(44.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = action.label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    modifier = Modifier
                        .background(Color(0xE60F172A), RoundedCornerShape(999.dp))
                        .border(1.dp, action.color.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        }
    }
}
