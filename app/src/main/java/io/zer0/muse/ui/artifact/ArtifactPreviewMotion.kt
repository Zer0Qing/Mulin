package io.zer0.muse.ui.artifact

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

internal sealed interface ArtifactPreviewArrival {
    data object WorkspaceFile : ArtifactPreviewArrival
    data class Version(val selection: Int) : ArtifactPreviewArrival
}

internal val LocalArtifactPreviewArrival = compositionLocalOf<ArtifactPreviewArrival?> { null }

@Composable
internal fun Modifier.revealArtifactPreview(): Modifier {
    val arrival = LocalArtifactPreviewArrival.current ?: return this
    val reducedMotion = MuseMotion.isReducedMotion()
    val selection = when (arrival) {
        ArtifactPreviewArrival.WorkspaceFile -> 1
        is ArtifactPreviewArrival.Version -> arrival.selection
    }
    val surface = MaterialTheme.colorScheme.surface
    val spec = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS, MuseAnimation.EaseOutCubic)
    val reveal = remember { Animatable(if (selection > 0 && !reducedMotion) MuseAlpha.mutedSurface else 0f) }
    var renderedSelection by remember { mutableIntStateOf(0) }
    LaunchedEffect(selection, reducedMotion) {
        val changed = selection != renderedSelection
        renderedSelection = selection
        if (reducedMotion) {
            reveal.snapTo(0f)
        } else if (changed) {
            if (reveal.value == 0f) reveal.snapTo(MuseAlpha.mutedSurface)
            reveal.animateTo(0f, spec)
        }
    }
    return drawWithContent {
        drawContent()
        if (!reducedMotion && reveal.value > 0f) drawRect(surface, alpha = reveal.value)
    }
}
