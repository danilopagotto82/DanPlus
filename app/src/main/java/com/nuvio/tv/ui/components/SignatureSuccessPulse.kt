package com.nuvio.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.tv.ui.v2.quality.LocalVisualQuality
import com.nuvio.tv.ui.v2.quality.VisualQualityTier

/** One bounded, non-interactive effect; only mounted/triggered by confirmed feedback. */
@Composable
internal fun SignatureSuccessPulse(confirmed: Boolean): Modifier {
    // Performance mode and Fire TV keep the existing static confirmation.
    val motionAllowed = LocalVisualQuality.current.tier != VisualQualityTier.PERFORMANCE &&
        !android.os.Build.MANUFACTURER.equals("Amazon", ignoreCase = true)
    if (!confirmed || !motionAllowed) return Modifier
    val scale = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        val motion = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (!motion.isFinite() || motion <= 0f) return@LaunchedEffect
        scale.animateTo(1.10f, tween(90))
        scale.animateTo(1f, tween(130))
    }
    return Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}
