package com.nuvio.tv.ui.components

import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.drawWithContent
import com.nuvio.tv.ui.brand.SignatureEditions
import com.nuvio.tv.ui.brand.SeasonalIntroPolicy
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.nuvio.tv.R

internal const val BrandWordmarkAspect = 3f
internal const val BrandMarkAspect = 543f / 399f

@Composable
fun BrandWordmark(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = 1f,
    drawableOverride: Int? = null,
    alignment: Alignment = Alignment.Center,
    previewTheme: String? = null
) {
    val edition = if (drawableOverride == null) currentSignatureEdition(previewTheme) else null
    val complete = edition?.complete
    if (complete != null) {
        Image(painterResource(complete), contentDescription, modifier,
            alignment = alignment, contentScale = contentScale, alpha = alpha)
        return
    }
    Image(
        painter = painterResource(drawableOverride ?: R.drawable.danplus_startup_logo),
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha
    )
}

@Composable
fun BrandMark(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = 1f,
    alignment: Alignment = Alignment.Center
) {
    Image(
        painter = painterResource(R.drawable.danplus_brand_mark),
        contentDescription = contentDescription,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha
    )
}

@Composable
internal fun currentSignatureEdition(preview: String? = null): com.nuvio.tv.ui.brand.SignatureEdition? {
    if (!SignatureEditions.available) return null
    val forcedTheme = preview ?: com.nuvio.tv.ui.v2.appearance.LocalCelebrationTestTheme.current
    if (forcedTheme != null) return SignatureEditions.resolve(forcedTheme)
    val mode = com.nuvio.tv.ui.v2.appearance.LocalV2Appearance.current?.celebrationMode ?: return null
    val context = androidx.compose.ui.platform.LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val theme = androidx.compose.runtime.produceState<String?>(null, mode, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                val now = java.time.ZonedDateTime.now()
                val reduced = android.provider.Settings.Global.getFloat(context.contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
                value = SeasonalIntroPolicy.theme(now.toLocalDate(), mode, reduced)
                val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                kotlinx.coroutines.delay(java.time.Duration.between(now, next).toMillis().coerceAtLeast(1000L))
            }
        }
    }
    return SignatureEditions.resolve(theme.value)
}

internal val LocalHomeFrame = androidx.compose.runtime.staticCompositionLocalOf<Int?> { null }

internal data class SignatureFrameSpec(
    val sw: Int, val sh: Int, val left: Int, val right: Int, val top: Int, val bottom: Int,
    val x1: Int, val x2: Int, val y1: Int, val y2: Int
)
internal data class SignatureFrameLayout(val sx: IntArray, val sy: IntArray, val dx: IntArray, val dy: IntArray)

internal fun approvedFrameSpec(id: Int): SignatureFrameSpec? = when (id) {
    R.drawable.danplus_home_recreated_christmas_focus -> SignatureFrameSpec(261, 334, 34, 225, 53, 304, 80, 94, 135, 195)
    R.drawable.danplus_home_recreated_new_year_focus -> SignatureFrameSpec(257, 340, 28, 224, 50, 313, 74, 90, 145, 190)
    R.drawable.danplus_home_recreated_carnival_br_focus -> SignatureFrameSpec(286, 352, 27, 226, 62, 327, 99, 112, 237, 260)
    R.drawable.danplus_home_approved_easter_focus -> SignatureFrameSpec(590, 735, 121, 475, 155, 681, 240, 285, 350, 410)
    R.drawable.danplus_home_approved_festa_junina_focus -> SignatureFrameSpec(672, 778, 124, 479, 139, 689, 230, 300, 350, 420)
    R.drawable.danplus_home_approved_valentines_br_focus -> SignatureFrameSpec(564, 728, 53, 448, 136, 672, 180, 240, 350, 410)
    R.drawable.danplus_home_approved_halloween_focus -> SignatureFrameSpec(722, 770, 130, 523, 130, 689, 230, 300, 350, 410)
    else -> null
}

internal fun signatureFrameLayout(spec: SignatureFrameSpec, width: Int, height: Int): SignatureFrameLayout? {
    if (width <= 0 || height <= 0 || width.toDouble() / height !in 0.60..0.74) return null
    val scale = minOf(width.toDouble() / (spec.right - spec.left),
        height.toDouble() / (spec.bottom - spec.top))
    fun axis(length: Int, a: Int, b: Int, c: Int, d: Int, target: Int): IntArray =
        intArrayOf(kotlin.math.round(-a * scale).toInt(), kotlin.math.round((c - a) * scale).toInt(),
            target + kotlin.math.round((d - b) * scale).toInt(),
            target + kotlin.math.round((length - b) * scale).toInt())
    val dx = axis(spec.sw, spec.left, spec.right, spec.x1, spec.x2, width)
    val dy = axis(spec.sh, spec.top, spec.bottom, spec.y1, spec.y2, height)
    if ((0 until 3).any { dx[it + 1] <= dx[it] || dy[it + 1] <= dy[it] }) return null
    return SignatureFrameLayout(intArrayOf(0, spec.x1, spec.x2, spec.sw),
        intArrayOf(0, spec.y1, spec.y2, spec.sh), dx, dy)
}

@Composable
internal fun homeFrame(focused: Boolean, portrait: Boolean = true): Modifier {
    val id = LocalHomeFrame.current?.takeIf { focused } ?: return Modifier
    val spec = approvedFrameSpec(id)
    if (spec != null) {
        if (!portrait) return Modifier
        val bitmap = ImageBitmap.imageResource(id)
        if (bitmap.width != spec.sw || bitmap.height != spec.sh) return Modifier
        return Modifier.drawWithContent {
            drawContent()
            val layout = signatureFrameLayout(spec, size.width.toInt(), size.height.toInt())
                ?: return@drawWithContent
            for (y in 0 until 3) for (x in 0 until 3) {
                drawImage(image = bitmap,
                    srcOffset = IntOffset(layout.sx[x], layout.sy[y]),
                    srcSize = IntSize(layout.sx[x + 1] - layout.sx[x], layout.sy[y + 1] - layout.sy[y]),
                    dstOffset = IntOffset(layout.dx[x], layout.dy[y]),
                    dstSize = IntSize(layout.dx[x + 1] - layout.dx[x], layout.dy[y + 1] - layout.dy[y]))
            }
        }
    }
    val frame = painterResource(id)
    return Modifier.drawWithContent {
        drawContent()
        if (id == R.drawable.danplus_signature_christmas_snowcap) {
            val capHeight = minOf(size.width * 48f / 640f, size.height * 0.10f)
            with(frame) { draw(androidx.compose.ui.geometry.Size(size.width, capHeight)) }
        } else with(frame) { draw(size) }
    }
}
