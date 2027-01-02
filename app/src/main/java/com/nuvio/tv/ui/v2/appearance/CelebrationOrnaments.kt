package com.nuvio.tv.ui.v2.appearance

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.scout.ScoutCelebrationPolicy
import com.nuvio.tv.ui.brand.SeasonalIntroPolicy
import com.nuvio.tv.ui.brand.SignatureEdition
import com.nuvio.tv.ui.brand.SignatureEditions
import com.nuvio.tv.ui.components.BrandWordmark
import com.nuvio.tv.ui.components.currentSignatureEdition
import com.nuvio.tv.ui.theme.NuvioTheme
import java.time.LocalDate

internal enum class CelebrationTestMode { INTRO, HOME, COMPLETE }
internal val LocalCelebrationTestLauncher = androidx.compose.runtime.staticCompositionLocalOf<((String, CelebrationTestMode) -> Unit)?> { null }
internal val LocalCelebrationTestTheme = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

@Composable
internal fun HomeCelebrationOrnaments(modifier: Modifier = Modifier) {
    val edition = currentSignatureEdition() ?: return
    SignatureFooter(edition, modifier)
}

/** Lightweight, zero-allocation top seasonal frame per celebration (Shield + Fire TV safe). */
@Composable
internal fun HomeCelebrationTopOrnaments(modifier: Modifier = Modifier) {
    val edition = currentSignatureEdition() ?: return
    val theme = SignatureEditions.themeOf(edition) ?: return
    val colors = SeasonalIntroPolicy.colors(theme)
    if (colors.isEmpty()) return
    val primary = Color(colors[0])
    val secondary = Color(colors.getOrElse(1) { colors[0] })
    val tertiary = Color(colors.getOrElse(2) { colors[0] })
    Canvas(modifier.fillMaxWidth().height(28.dp)) {
        val w = size.width
        val h = size.height
        when (theme) {
            "christmas" -> {
                // Soft accumulated snow cornice along the top edge with warm fairy light accents
                val snowPath = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(w, 0f)
                    lineTo(w, h * 0.58f)
                    cubicTo(w * 0.85f, h * 0.88f, w * 0.72f, h * 0.30f, w * 0.56f, h * 0.55f)
                    cubicTo(w * 0.40f, h * 0.80f, w * 0.24f, h * 0.28f, w * 0.12f, h * 0.62f)
                    cubicTo(w * 0.05f, h * 0.76f, 0f, h * 0.50f, 0f, h * 0.50f)
                    close()
                }
                drawPath(snowPath, Color(0xFFEAF4FF).copy(alpha = 0.24f))
                drawPath(snowPath, Color(0xFFFFFFFF).copy(alpha = 0.34f), style = Stroke(width = 1.2.dp.toPx()))
                val dots = floatArrayOf(0.08f, 0.22f, 0.38f, 0.62f, 0.78f, 0.92f)
                dots.forEachIndexed { idx, frac ->
                    val cx = w * frac
                    val cy = h * (if (idx % 2 == 0) 0.42f else 0.30f)
                    drawCircle(Color(0xFFFFE7A0).copy(alpha = 0.28f), 6.dp.toPx(), Offset(cx, cy))
                    drawCircle(Color(0xFFFFF4CC).copy(alpha = 0.82f), 2.dp.toPx(), Offset(cx, cy))
                }
            }
            "new_year" -> {
                // Art-Deco champagne-gold double hairline + central diamond crest
                val y1 = 4.dp.toPx()
                val y2 = 8.dp.toPx()
                drawLine(primary.copy(alpha = 0.45f), Offset(w * 0.06f, y1), Offset(w * 0.94f, y1), 1.dp.toPx())
                drawLine(secondary.copy(alpha = 0.28f), Offset(w * 0.14f, y2), Offset(w * 0.86f, y2), 0.8.dp.toPx())
                val cx = w * 0.5f
                val d = Path().apply {
                    moveTo(cx, 1.dp.toPx())
                    lineTo(cx + 8.dp.toPx(), 7.dp.toPx())
                    lineTo(cx, 13.dp.toPx())
                    lineTo(cx - 8.dp.toPx(), 7.dp.toPx())
                    close()
                }
                drawPath(d, secondary.copy(alpha = 0.65f), style = Stroke(width = 1.2.dp.toPx()))
                drawCircle(primary.copy(alpha = 0.85f), 2.dp.toPx(), Offset(cx, 7.dp.toPx()))
            }
            "carnival_br" -> {
                // Flowing serpentine ribbons on both upper corners
                for (side in 0..1) {
                    val startX = if (side == 0) 0f else w
                    val dir = if (side == 0) 1f else -1f
                    val ribbon1 = Path().apply {
                        moveTo(startX, 4.dp.toPx())
                        cubicTo(startX + dir * w * 0.08f, h * 0.85f, startX + dir * w * 0.16f, 2.dp.toPx(), startX + dir * w * 0.24f, h * 0.60f)
                    }
                    val ribbon2 = Path().apply {
                        moveTo(startX, 10.dp.toPx())
                        cubicTo(startX + dir * w * 0.06f, 2.dp.toPx(), startX + dir * w * 0.14f, h * 0.92f, startX + dir * w * 0.20f, h * 0.35f)
                    }
                    drawPath(ribbon1, primary.copy(alpha = 0.55f), style = Stroke(width = 2.dp.toPx()))
                    drawPath(ribbon2, secondary.copy(alpha = 0.50f), style = Stroke(width = 1.6.dp.toPx()))
                    drawCircle(tertiary.copy(alpha = 0.72f), 2.5.dp.toPx(), Offset(startX + dir * w * 0.24f, h * 0.60f))
                }
            }
            "easter" -> {
                // Soft pastel festoon arcs with pearlescent beads
                val segs = 6
                val step = w / segs
                for (i in 0 until segs) {
                    val x0 = i * step
                    val x1 = x0 + step
                    val arc = Path().apply {
                        moveTo(x0, 2.dp.toPx())
                        cubicTo(x0 + step * 0.33f, h * 0.65f, x0 + step * 0.67f, h * 0.65f, x1, 2.dp.toPx())
                    }
                    drawPath(arc, (if (i % 2 == 0) primary else secondary).copy(alpha = 0.38f), style = Stroke(width = 1.3.dp.toPx()))
                    drawCircle(Color.White.copy(alpha = 0.55f), 2.dp.toPx(), Offset(x0 + step * 0.5f, h * 0.48f))
                }
            }
            "festa_junina" -> {
                // Pennant garland flags anchored cleanly at both top corners
                for (side in 0..1) {
                    val count = 6
                    for (k in 0 until count) {
                        val fx = if (side == 0) 20.dp.toPx() + k * 28.dp.toPx() else w - 20.dp.toPx() - k * 28.dp.toPx()
                        val fy = 2.dp.toPx() + k * 1.5.dp.toPx()
                        val fw = 9.dp.toPx()
                        val fh = 15.dp.toPx()
                        val flag = Path().apply {
                            moveTo(fx - fw, fy)
                            lineTo(fx + fw, fy)
                            lineTo(fx + fw * 0.85f, fy + fh)
                            lineTo(fx, fy + fh * 0.65f)
                            lineTo(fx - fw * 0.85f, fy + fh)
                            close()
                        }
                        drawPath(flag, (if (k % 2 == 0) primary else secondary).copy(alpha = 0.55f))
                    }
                }
            }
            "valentines_br" -> {
                // Soft champagne & rose canopy line with subtle center sparkle
                drawLine(primary.copy(alpha = 0.40f), Offset(w * 0.10f, 5.dp.toPx()), Offset(w * 0.90f, 5.dp.toPx()), 1.1.dp.toPx())
                drawCircle(secondary.copy(alpha = 0.24f), 11.dp.toPx(), Offset(w * 0.5f, 5.dp.toPx()))
                drawCircle(primary.copy(alpha = 0.78f), 2.5.dp.toPx(), Offset(w * 0.5f, 5.dp.toPx()))
            }
            "halloween" -> {
                // Delicate corner spiderweb lines on upper corners
                for (side in 0..1) {
                    val ox = if (side == 0) 0f else w
                    val dir = if (side == 0) 1f else -1f
                    val rays = arrayOf(
                        Offset(ox + dir * 72.dp.toPx(), 6.dp.toPx()),
                        Offset(ox + dir * 56.dp.toPx(), 16.dp.toPx()),
                        Offset(ox + dir * 32.dp.toPx(), 24.dp.toPx())
                    )
                    rays.forEach { end ->
                        drawLine(secondary.copy(alpha = 0.36f), Offset(ox, 0f), end, 0.9.dp.toPx())
                    }
                    val web = Path().apply {
                        moveTo(ox + dir * 48.dp.toPx(), 4.dp.toPx())
                        cubicTo(ox + dir * 40.dp.toPx(), 12.dp.toPx(), ox + dir * 28.dp.toPx(), 16.dp.toPx(), ox + dir * 18.dp.toPx(), 20.dp.toPx())
                    }
                    drawPath(web, primary.copy(alpha = 0.35f), style = Stroke(width = 0.9.dp.toPx()))
                }
            }
        }
    }
}

@Composable
internal fun CelebrationPreview(previewTheme: String? = null) {
    val theme = ScoutCelebrationPolicy.previewTheme(LocalDate.now(), previewTheme, SignatureEditions.themes)
    val edition = SignatureEditions.resolve(theme)
    Column {
        Text(
            stringResource(when {
                edition == null -> R.string.danplus_celebrations_no_preview
                previewTheme != null -> R.string.danplus_celebrations_preview_only
                else -> R.string.danplus_celebrations_preview
            }),
            style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextSecondary
        )
        if (edition != null) {
            BrandWordmark(Modifier.height(48.dp), previewTheme = theme)
            SignatureFooter(edition)
        }
    }
}

/** Same registered art and footer on Home and preview; no input, animation or remote media. */
@Composable
private fun SignatureFooter(edition: SignatureEdition, modifier: Modifier = Modifier) {
    val footer = edition.footer ?: return
    val theme = SignatureEditions.themeOf(edition) ?: return
    val snow = footer == R.drawable.danplus_signature_christmas_snowbank
    val approved = when (footer) {
        R.drawable.danplus_home_recreated_christmas_footer,
        R.drawable.danplus_home_recreated_new_year_footer,
        R.drawable.danplus_home_recreated_carnival_br_footer,
        R.drawable.danplus_home_approved_easter_footer,
        R.drawable.danplus_home_approved_festa_junina_footer,
        R.drawable.danplus_home_approved_valentines_br_footer,
        R.drawable.danplus_home_approved_halloween_footer -> true
        else -> false
    }
    Box(modifier.fillMaxWidth().height(if (snow || approved) 42.dp else 24.dp)) {
        if (approved) ApprovedSignatureFooter(footer, Modifier.matchParentSize())
        else {
            Image(painterResource(footer), null, Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
            if (!snow) SignatureCornerAccents(theme, Modifier.matchParentSize())
        }
    }
}

/** Five slices: preserve both illustrated corners and central ornament at uniform scale.
 * Only the two connecting ribbon sections expand to fill the available width. */
internal data class SignatureFooterLayout(val source: IntArray, val target: IntArray, val height: Int)

internal fun signatureFooterLayout(sw: Int, sh: Int, tw: Int, th: Int): SignatureFooterLayout? {
    if (sw < 100 || sh <= 0 || tw < 5 || th <= 0) return null
    val cuts = intArrayOf(0, sw * 27 / 100, sw * 44 / 100, sw * 56 / 100, sw * 73 / 100, sw)
    val scale = minOf(tw.toDouble() / sw, th.toDouble() / sh)
    val left = ((cuts[1] - cuts[0]) * scale).toInt()
    val middle = ((cuts[3] - cuts[2]) * scale).toInt()
    val right = ((cuts[5] - cuts[4]) * scale).toInt()
    val bridges = tw - left - middle - right
    val bridge1 = bridges / 2
    val dest = intArrayOf(0, left, left + bridge1, left + bridge1 + middle,
        tw - right, tw)
    if ((0 until 5).any { dest[it + 1] <= dest[it] }) return null
    val height = (sh * scale).toInt().coerceIn(1, th)
    return SignatureFooterLayout(cuts, dest, height)
}

/** Approved PNGs: measured bottom rows contain no alpha above 12/255.
 * Match original dimensions; unknown/replaced assets keep their original bounds. */
internal fun signatureFooterBottomTrim(id: Int, width: Int, height: Int): Int = when (id) {
    R.drawable.danplus_home_recreated_christmas_footer -> if (width == 983 && height == 109) 9 else 0
    R.drawable.danplus_home_recreated_new_year_footer -> if (width == 965 && height == 129) 8 else 0
    R.drawable.danplus_home_recreated_carnival_br_footer -> if (width == 976 && height == 95) 8 else 0
    R.drawable.danplus_home_approved_easter_footer -> if (width == 1672 && height == 201) 39 else 0
    R.drawable.danplus_home_approved_festa_junina_footer -> if (width == 1672 && height == 163) 18 else 0
    R.drawable.danplus_home_approved_valentines_br_footer -> if (width == 1672 && height == 201) 15 else 0
    R.drawable.danplus_home_approved_halloween_footer -> if (width == 1672 && height == 171) 8 else 0
    else -> 0
}

/** Keep the original five-slice scale; round only the final vertical pixel extent. */
internal fun signatureFooterVisibleHeight(sourceHeight: Int, originalHeight: Int, trim: Int): Int {
    if (sourceHeight <= 0 || originalHeight <= 0) return 0
    val visible = sourceHeight - trim.coerceIn(0, sourceHeight - 1)
    return ((originalHeight.toLong() * visible + sourceHeight / 2) / sourceHeight)
        .toInt().coerceIn(1, originalHeight)
}

@Composable
private fun ApprovedSignatureFooter(id: Int, modifier: Modifier) {
    val bitmap = ImageBitmap.imageResource(id)
    Canvas(modifier) {
        val layout = signatureFooterLayout(bitmap.width, bitmap.height, size.width.toInt(), size.height.toInt())
            ?: return@Canvas
        val trim = signatureFooterBottomTrim(id, bitmap.width, bitmap.height)
        val visibleSourceHeight = bitmap.height - trim
        val visibleHeight = signatureFooterVisibleHeight(bitmap.height, layout.height, trim)
        val y = size.height.toInt() - visibleHeight
        for (i in 0 until 5) {
            drawImage(
                image = bitmap,
                srcOffset = IntOffset(layout.source[i], 0),
                srcSize = IntSize(layout.source[i + 1] - layout.source[i], visibleSourceHeight),
                dstOffset = IntOffset(layout.target[i], y),
                dstSize = IntSize(layout.target[i + 1] - layout.target[i], visibleHeight)
            )
        }
    }
}

/** Bounded static corner ornaments. Keep the center and the poster area unobstructed. */
@Composable
private fun SignatureCornerAccents(theme: String, modifier: Modifier = Modifier) {
    val colors = SeasonalIntroPolicy.colors(theme)
    if (colors.isEmpty()) return
    Canvas(modifier) {
        val width = minOf(size.width * .16f, 120.dp.toPx())
        val unit = minOf(size.height / 4f, width / 13f, 5.dp.toPx())
        if (unit <= 0f) return@Canvas
        for (side in 0..1) {
            for (i in 0..3) {
                val inset = unit * (2f + i * 3f)
                val x = if (side == 0) inset else size.width - inset
                val y = size.height * (.42f + (i % 2) * .13f)
                val color = Color(colors[(i + side) % colors.size]).copy(alpha = .82f)
                val p = Offset(x, y)
                when (theme) {
                    "carnival_br" -> {
                        val ribbon = Path().apply {
                            moveTo(x - unit, y + unit)
                            cubicTo(x - unit, y - 2 * unit, x + unit, y + 2 * unit, x + unit, y - unit)
                        }
                        drawPath(ribbon, color, style = Stroke(width = unit * .36f))
                        drawRect(color, Offset(x - unit * .2f, y - unit * 1.35f), Size(unit * .55f, unit * .38f))
                    }
                    "festa_junina" -> {
                        val flag = Path().apply {
                            moveTo(x - unit, y - unit)
                            lineTo(x + unit, y - unit)
                            lineTo(x + unit, y + unit)
                            lineTo(x, y + unit * .35f)
                            lineTo(x - unit, y + unit)
                            close()
                        }
                        drawPath(flag, color)
                    }
                    "easter" -> {
                        drawOval(color, Offset(x - unit * .65f, y - unit), Size(unit * 1.3f, unit * 2))
                        drawLine(Color.White.copy(alpha = .65f), Offset(x - unit * .5f, y), Offset(x + unit * .5f, y), unit * .18f)
                    }
                    "valentines_br" -> {
                        val heart = Path().apply {
                            moveTo(x, y + unit)
                            cubicTo(x - unit * 2, y - unit * .35f, x - unit * .5f, y - unit * 1.65f, x, y - unit * .55f)
                            cubicTo(x + unit * .5f, y - unit * 1.65f, x + unit * 2, y - unit * .35f, x, y + unit)
                            close()
                        }
                        drawPath(heart, color)
                    }
                    "halloween" -> {
                        drawOval(color, Offset(x - unit, y - unit * .72f), Size(unit * 2, unit * 1.44f))
                        drawLine(color, Offset(x, y - unit * .7f), Offset(x + unit * .25f, y - unit * 1.12f), unit * .25f)
                    }
                    else -> {
                        drawLine(color, Offset(x - unit, y), Offset(x + unit, y), unit * .25f)
                        drawLine(color, Offset(x, y - unit), Offset(x, y + unit), unit * .25f)
                        drawCircle(color, unit * .18f, p)
                    }
                }
            }
        }
    }
}
