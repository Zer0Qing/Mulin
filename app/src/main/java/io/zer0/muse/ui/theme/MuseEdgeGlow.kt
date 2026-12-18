package io.zer0.muse.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 全局按压反馈。按压时只在组件形状内叠加柔和的整面压感，避免边缘黑白光晕和触点热点。
 * 形状与主题深浅在组合期快照，绘制节点只执行 GPU 绘制。
 */

/** 整面压感强度令牌。 */
@Immutable
data class MuseGlowConfig(val peakAlpha: Float)

object MuseGlowTokens {
    val Light = MuseGlowConfig(peakAlpha = 0.045f)
    val Dark = MuseGlowConfig(peakAlpha = 0.06f)

    fun forTheme(darkTheme: Boolean): MuseGlowConfig = if (darkTheme) Dark else Light
}

/** 组件轮廓形状提供者（组合期快照给指示工厂；默认按钮档 12dp）。 */
val LocalMuseGlowShape = compositionLocalOf<Shape> { RoundedCornerShape(MuseCornerRadius.BUTTON.dp) }

/** 就近声明凝光轮廓形状的快捷包装，供 MuseSurface/GlassIsland/MuseListItem 使用。 */
@Composable
fun MuseGlowShapeProvider(shape: Shape, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMuseGlowShape provides shape, content = content)
}

/**
 * 组合期快照构造的凝光工厂：节点全部参数在可组合上下文求值。
 *
 * 深色判定与形状都来自 CompositionLocal，绘制期零读取。
 */
@Composable
fun edgeGlowIndication(): IndicationNodeFactory = MuseEdgeGlowIndication(
    shape = LocalMuseGlowShape.current,
    darkTheme = LocalIsDarkTheme.current,
)

/** 边缘凝光工厂。默认构造保持与 [MuseNoRippleIndication] 相同的调用面。 */
@Immutable
class MuseEdgeGlowIndication(
    private val shape: Shape = RoundedCornerShape(MuseCornerRadius.BUTTON.dp),
    private val darkTheme: Boolean = false,
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode = EdgeGlowDrawNode(interactionSource, shape, darkTheme)

    // IndicationNodeFactory 契约：相等性参与 Compose 优化，按参数值比较。
    override fun equals(other: Any?): Boolean = other is MuseEdgeGlowIndication && other.shape == shape && other.darkTheme == darkTheme

    override fun hashCode(): Int = 31 * (31 * shape.hashCode() + darkTheme.hashCode()) + 0x4D757667
}

private class EdgeGlowDrawNode(
    private val interactionSource: InteractionSource,
    private val shape: Shape,
    darkTheme: Boolean,
) : Modifier.Node(), DrawModifierNode {

    private val cfg = MuseGlowTokens.forTheme(darkTheme)
    private val glowColor = if (darkTheme) Color.White else Color.Black
    private val progress = Animatable(0f)

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collectLatest { interaction: Interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        progress.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = 1500f))
                    }
                    is PressInteraction.Release, is PressInteraction.Cancel -> {
                        progress.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 1200f))
                    }
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val p = progress.value
        if (p <= 0.001f) return

        val alpha = cfg.peakAlpha * p

        val outline = shape.createOutline(size, layoutDirection, this)
        clipPath(shapeOutlinePath(outline)) {
            drawRect(color = glowColor.copy(alpha = alpha), size = size)
        }
    }
}

/** 由形状 Outline 生成用于裁剪的 Path（Rectangle/Rounded/Generic 均为公开几何数据）。 */
private fun shapeOutlinePath(outline: Outline): Path = Path().apply {
    when (outline) {
        is Outline.Rectangle -> addRect(outline.rect)
        is Outline.Rounded -> addRoundRect(outline.roundRect)
        is Outline.Generic -> addPath(outline.path)
    }
}

