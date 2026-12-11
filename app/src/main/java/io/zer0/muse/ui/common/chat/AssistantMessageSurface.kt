package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape

@Composable
internal fun AssistantMessageSurface(
    bubbleless: Boolean,
    shape: Shape,
    color: Color,
    modifier: Modifier = Modifier,
    contentColor: Color = contentColorFor(color),
    border: BorderStroke? = null,
    content: @Composable () -> Unit,
) {
    if (bubbleless) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Box(modifier) { content() }
        }
    } else {
        Surface(modifier = modifier, shape = shape, color = color, contentColor = contentColor, border = border) { content() }
    }
}
