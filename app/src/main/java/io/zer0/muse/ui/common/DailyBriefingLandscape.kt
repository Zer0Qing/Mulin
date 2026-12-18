package io.zer0.muse.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import kotlin.random.Random

private const val PAPER_FLIGHT_ANGLE = 8f
private const val PAPER_PERSPECTIVE_ANGLE = 10f
private const val PAPER_LIFT_CURVE_FACTOR = 4f
private const val PAPER_STACK_ANGLE = 1.5f
private const val PAPER_STACK_SCALE = 0.96f
private const val PAPER_FIBER_COUNT = 160

internal enum class BriefingSheet(val depth: Float) {
    Older(0f),
    Current(1f),
    Newer(2f),
}

@Composable
internal fun DailyBriefingPaperSheet(
    sheet: BriefingSheet,
    motion: BriefingPaperMotion,
    reducedMotion: Boolean,
    colors: BriefingPaperColors,
    content: @Composable () -> Unit,
) {
    val shape = MuseShapes.largeCard
    val texture = if (LocalMuseHighContrast.current) Modifier else Modifier.paperFibers(colors.ink)
    val layer = if (reducedMotion) {
        Modifier.clip(shape)
    } else {
        Modifier.graphicsLayer {
            this.shape = shape
            clip = true
            val position = motion.position
            val flight = when (sheet) {
                BriefingSheet.Current -> -position.coerceAtMost(0f)
                BriefingSheet.Older -> 0f
                BriefingSheet.Newer -> 1f - position.coerceAtLeast(0f)
            }
            val depth = when (sheet) {
                BriefingSheet.Current -> position.coerceAtLeast(0f)
                BriefingSheet.Older -> 1f + position.coerceAtMost(0f)
                BriefingSheet.Newer -> 0f
            }
            val lift = PAPER_LIFT_CURVE_FACTOR * flight * (1f - flight)
            transformOrigin = TransformOrigin(1f, 1f)
            translationX = -paperTravel(size.width, size.height) * flight
            translationY = MuseSpacing.sm.toPx() * depth - MuseSpacing.md.toPx() * lift
            rotationZ = PAPER_STACK_ANGLE * depth - PAPER_FLIGHT_ANGLE * flight
            rotationY = PAPER_PERSPECTIVE_ANGLE * lift
            val scale = 1f - depth * (1f - PAPER_STACK_SCALE)
            scaleX = scale
            scaleY = scale
            shadowElevation = MuseElevation.low.toPx() + MuseElevation.floating.toPx() * lift
        }
    }
    Box(
        Modifier.fillMaxSize()
            .zIndex(sheet.depth)
            .then(layer)
            .background(colors.sheet)
            .border(MuseBorderWidth.hairline, colors.rule, shape)
            .then(texture),
    ) {
        content()
    }
}

/** 静止态叠纸底边轮廓，零内容测量开销，强化刊物卡片叠的物理层次。 */
@Composable
internal fun BriefingPaperStackRim(
    colors: BriefingPaperColors,
    modifier: Modifier = Modifier,
) {
    val shape = MuseShapes.largeCard
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = MuseSpacing.smTight.toPx()
                rotationZ = 1.2f
                scaleX = 0.965f
                scaleY = 0.985f
                alpha = 0.72f
            }
            .clip(shape)
            .background(colors.sheet)
            .border(MuseBorderWidth.hairline, colors.rule, shape),
    )
}

private fun Modifier.paperFibers(ink: Color): Modifier = drawWithCache {
    val random = Random(0)
    val length = MuseSpacing.xs.toPx()
    val fibers = Path()
    repeat(PAPER_FIBER_COUNT) {
        val point = Offset(random.nextFloat() * size.width, random.nextFloat() * size.height)
        fibers.moveTo(point.x, point.y)
        fibers.lineTo(point.x + random.nextFloat() * length, point.y + random.nextFloat() * length)
    }
    val fiberInk = ink.copy(alpha = MuseAlpha.rowPressed)
    val stroke = Stroke(width = MuseBorderWidth.hairline.toPx())
    onDrawBehind { drawPath(fibers, fiberInk, style = stroke) }
}
