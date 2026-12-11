package io.zer0.muse.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.zer0.muse.data.ChatGradient

internal fun ChatGradient.brush(): Brush =
    Brush.linearGradient(listOf(Color(startColorArgb.toInt()), Color(endColorArgb.toInt())))

internal fun ChatGradient.isDark(): Boolean =
    (Color(startColorArgb.toInt()).luminance() + Color(endColorArgb.toInt()).luminance()) / 2f < 0.5f
