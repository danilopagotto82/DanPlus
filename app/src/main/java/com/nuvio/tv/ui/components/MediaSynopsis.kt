package com.nuvio.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

/** Preview reads in place; detail actions remain the route to the complete title. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MediaSynopsis(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
    adaptiveHeight: Boolean = false,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = NuvioTheme.colors.TextPrimary
) {
    val source = text.trim()
    AutoScrollingText(
        text = source,
        style = style.copy(textDirection = source.contentTextDirection()),
        color = color,
        maxLines = maxLines,
        autoScrollEnabled = true,
        modifier = modifier.fillMaxWidth()
    )
}
