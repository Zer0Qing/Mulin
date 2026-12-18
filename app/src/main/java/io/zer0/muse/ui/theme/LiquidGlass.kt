package io.zer0.muse.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens

@Composable
internal fun supportsGlassBackdrop(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && LocalView.current.isHardwareAccelerated

@Composable
internal fun rememberGlassBackdrop(config: LiquidGlassConfig): LayerBackdrop? =
    if (config.needsBackdrop && !MuseMotion.isReducedMotion() && supportsGlassBackdrop() && !LocalInsideBackdropRecorder.current) {
        rememberLayerBackdrop()
    } else {
        null
    }

/** 供普通对话顶栏渐进毛玻璃使用的采样层，在硬件加速且非低内存设备上自动启用。 */
@Composable
internal fun rememberProgressiveHeaderBackdrop(): LayerBackdrop? =
    if (!MuseMotion.isReducedMotion() && supportsGlassBackdrop() && !LocalInsideBackdropRecorder.current) {
        rememberLayerBackdrop()
    } else {
        null
    }

@Composable
internal fun canRenderProgressiveHeaderBlur(backdrop: Backdrop? = LocalLayerBackdrop.current): Boolean =
    backdrop != null && !MuseMotion.isReducedMotion() && supportsGlassBackdrop() && !LocalInsideBackdropRecorder.current

/**
 * 顶部渐进式毛玻璃模糊：对底层内容应用实时高斯模糊，再通过垂直 Alpha 遮罩由顶至底平滑消融至透明。
 */
internal fun Modifier.progressiveHeaderBlur(
    backdrop: Backdrop,
    blurRadius: Dp = 18.dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawBackdrop(
        backdrop = backdrop,
        shape = { RectangleShape },
        effects = { blur(blurRadius.toPx()) },
        highlight = null,
        shadow = null,
        innerShadow = null,
    )
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0.00f to Color.Black,
                0.50f to Color.Black.copy(alpha = 0.84f),
                0.78f to Color.Black.copy(alpha = 0.34f),
                1.00f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

internal fun Modifier.recordGlassBackdrop(backdrop: LayerBackdrop?): Modifier = if (backdrop != null) layerBackdrop(backdrop) else this

@Composable
internal fun conversationGlassBackdrop(background: LayerBackdrop?, messages: LayerBackdrop?): Backdrop? =
    if (background != null && messages != null) rememberCombinedBackdrop(background, messages) else background ?: messages

/** Recorders draw their own content and must never sample the captured layer. */
@Composable
internal fun glassSurfaceModifier(
    shape: Shape,
    surfaceColor: Color,
    config: LiquidGlassConfig,
    backdrop: Backdrop? = LocalLayerBackdrop.current,
    role: GlassRole = GlassRole.CONTROL,
): Modifier {
    if (usesSolidGlassFallback(config.highContrast, MuseMotion.isReducedMotion())) {
        return Modifier.background(surfaceColor.copy(alpha = 1f), shape)
    }

    val recording = LocalInsideBackdropRecorder.current
    val allowsGlass = config.allowsGlassFor(role)
    val supportsBackdrop = allowsGlass && config.needsBackdrop && backdrop != null && !recording && supportsGlassBackdrop()
    val treatment = config.treatment(supportsBackdrop, backdrop != null, recording)
    if (!allowsGlass) return Modifier.background(surfaceColor, shape)

    val colors = MaterialTheme.colorScheme
    val material = remember(config, role, surfaceColor, colors.onSurface, colors.onSurfaceVariant) {
        resolveGlass(config, role, surfaceColor, colors.onSurface, colors.onSurfaceVariant)
    }
    val finish = remember(material) { GlassFinish(material) }
    val lift = if (recording || material.elevation <= MuseElevation.none) {
        Modifier
    } else {
        Modifier.shadow(
            material.elevation,
            shape,
            clip = false,
        )
    }
    return when (treatment) {
        GlassTreatment.SOLID -> lift.background(material.tint, shape)
        GlassTreatment.TONAL -> lift.clip(shape).background(material.fallbackTint).background(finish.reflection).glassRim(shape, finish)
        GlassTreatment.BACKDROP -> lift.backdropGlass(requireNotNull(backdrop), shape, material, finish).glassRim(shape, finish)
    }
}

private fun Modifier.backdropGlass(backdrop: Backdrop, shape: Shape, material: GlassMaterial, finish: GlassFinish): Modifier {
    val supportsLens = shape is CornerBasedShape
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            if (material.blur.value > 0f) blur(material.blur.toPx())
            // Preserve background blur for shapes without a supported corner model.
            if (supportsLens && material.refraction.value > 0f) {
                lens(
                    refractionHeight = material.lensDepth.toPx(),
                    refractionAmount = material.refraction.toPx(),
                    chromaticAberration = false,
                )
            }
        },
        highlight = null,
        shadow = null,
        innerShadow = null,
        onDrawSurface = {
            drawRect(finish.tint)
            drawRect(finish.reflection)
        },
    )
}

private class GlassFinish(material: GlassMaterial) {
    val tint = material.tint.copy(alpha = material.tintAlpha)
    val reflection = Brush.verticalGradient(
        0f to Color.White.copy(alpha = material.faceLight * (1f - material.tintAlpha)),
        0.38f to Color.White.copy(alpha = 0f),
        1f to Color.White.copy(alpha = 0f),
    )
    val rim = Brush.linearGradient(
        0f to Color.White.copy(alpha = material.edgeLight),
        0.32f to Color.White.copy(alpha = material.edgeLight * 0.32f),
        0.62f to Color.Black.copy(alpha = 0f),
        1f to Color.Black.copy(alpha = material.edgeDark),
    )
    val rimWidth = if (material.refraction.value >= 3f) MuseBorderWidth.thin else MuseBorderWidth.hairline
}

private fun Modifier.glassRim(shape: Shape, finish: GlassFinish): Modifier =
    border(width = finish.rimWidth, brush = finish.rim, shape = shape)

val LocalLiquidGlass = staticCompositionLocalOf { LiquidGlassConfig() }
val LocalLayerBackdrop = staticCompositionLocalOf<Backdrop?> { null }
val LocalInsideBackdropRecorder = staticCompositionLocalOf { false }
