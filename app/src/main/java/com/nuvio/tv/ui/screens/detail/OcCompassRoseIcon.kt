package com.nuvio.tv.ui.screens.detail

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom 4-point Compass Rose vector icon for Ordem Certa timeline recaps on TV.
 * Uses pure Compose vector paths so it stays crisp at any TV density without extra icon packs.
 */
internal val OcCompassRoseIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "OcCompassRose",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        // Outer precision ring
        path(
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(12f, 2.5f)
            arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 21.5f)
            arcTo(9.5f, 9.5f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 2.5f)
            close()
        }
        // North-South-East-West 4-point star rose (solid)
        path(fill = SolidColor(Color.White)) {
            moveTo(12f, 4.4f)
            lineTo(13.7f, 10.3f)
            lineTo(19.6f, 12f)
            lineTo(13.7f, 13.7f)
            lineTo(12f, 19.6f)
            lineTo(10.3f, 13.7f)
            lineTo(4.4f, 12f)
            lineTo(10.3f, 10.3f)
            close()
        }
        // Center jewel cutout dot (subtle ring accent)
        path(
            fill = null,
            stroke = SolidColor(Color.Black.copy(alpha = 0.55f)),
            strokeLineWidth = 1.2f
        ) {
            moveTo(12f, 10.8f)
            arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 13.2f)
            arcTo(1.2f, 1.2f, 0f, isMoreThanHalf = true, isPositiveArc = false, 12f, 10.8f)
            close()
        }
    }.build()
}
