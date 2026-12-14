package io.zer0.muse.ui.common.surface

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.tiny

/**
 * B1-05: 通用列表骨架屏。
 *
 * 用单条 InfiniteTransition 驱动的扫光 Brush 为会话卡片、头像行、记忆条目
 * 提供与聊天流一致的低成本 shimmer 视觉。
 */
@Composable
private fun skeletonFill(): Modifier {
    val base = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
    if (MuseMotion.isReducedMotion()) return Modifier.background(base)
    val highlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val transition = rememberInfiniteTransition(label = "muse_shimmer")
    val position = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = MuseMotion.tween(MuseAnimation.LOOP_EXTRA_SLOW_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "muse_shimmer_translate",
    )
    // The enclosing shape clips the sweep. Cache the shader for each size.
    return Modifier.drawWithCache {
        val width = size.width.coerceAtLeast(1f)
        val gradient = Brush.horizontalGradient(listOf(base, highlight, base), startX = width, endX = width * 2f)
        val band = androidx.compose.ui.geometry.Size(width * 3f, size.height)
        onDrawBehind {
            translate(left = (position.value - 1f) * width * 2f) {
                drawRect(gradient, size = band)
            }
        }
    }
}

@Composable
fun SessionCardSkeleton(modifier: Modifier = Modifier) {
    SkeletonCard(modifier, skeletonFill())
}

@Composable
internal fun SessionCardSkeletons(count: Int, modifier: Modifier = Modifier) {
    val fill = skeletonFill()
    Column(
        modifier = modifier.progressSemantics(),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
    ) {
        repeat(count) { SkeletonCard(Modifier, fill) }
    }
}

@Composable
private fun SkeletonCard(modifier: Modifier, fill: Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(MuseShapes.large)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .padding(MusePaddings.cardInner),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .then(fill),
                )
                Column(
                    modifier = Modifier.padding(start = MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(14.dp)
                            .clip(MuseShapes.tiny)
                            .then(fill),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.35f)
                            .height(10.dp)
                            .clip(MuseShapes.tiny)
                            .then(fill),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(12.dp)
                    .clip(MuseShapes.tiny)
                    .then(fill),
            )
        }
    }
}

@Composable
fun AvatarRowSkeleton(modifier: Modifier = Modifier) {
    val fill = skeletonFill()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(MuseShapes.large)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
            .padding(MusePaddings.itemGap),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(MuseIconSizes.iconLarge)
                .clip(CircleShape)
                .then(fill),
        )
        Column(
            modifier = Modifier.padding(start = MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.45f)
                    .height(14.dp)
                    .clip(MuseShapes.tiny)
                    .then(fill),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.3f)
                    .height(10.dp)
                    .clip(MuseShapes.tiny)
                    .then(fill),
            )
        }
    }
}

private object MuseIconSizes {
    val iconLarge: androidx.compose.ui.unit.Dp = 40.dp
}
