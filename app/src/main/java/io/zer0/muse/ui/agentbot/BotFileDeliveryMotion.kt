package io.zer0.muse.ui.agentbot

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.delay

private const val DOT_COUNT = 3

private class BotDeliveryTurn(files: List<String>) {
    val seenFiles = files.toMutableSet()
    var sawWorking = false
}

/**
 * Observes only the visible turn. The initial snapshot is the baseline, even if
 * its working or published state was restored during navigation.
 */
@Composable
internal fun rememberBotDeliveryAnimation(
    sessionId: String,
    requestId: String?,
    workingThisRequest: Boolean,
    verifiedFileKeys: List<String>,
): String? {
    val reducedMotion = MuseMotion.isReducedMotion()
    val duration = MuseMotion.duration(MuseAnimation.NORMAL_MS)
    val turn = remember(sessionId, requestId) { BotDeliveryTurn(verifiedFileKeys) }
    var animationKey by remember(turn) { mutableStateOf<String?>(null) }
    val eligibleArrival = if (requestId != null && !reducedMotion && turn.sawWorking) {
        verifiedFileKeys.firstOrNull { it !in turn.seenFiles }
    } else {
        null
    }
    LaunchedEffect(turn, workingThisRequest, verifiedFileKeys, reducedMotion) {
        turn.seenFiles.addAll(verifiedFileKeys)
        if (eligibleArrival != null) {
            animationKey = eligibleArrival
            turn.sawWorking = false
        } else if (requestId != null && workingThisRequest) {
            turn.sawWorking = true
        }
    }
    LaunchedEffect(animationKey, reducedMotion) {
        if (animationKey == null) return@LaunchedEffect
        if (!reducedMotion) delay(duration.toLong())
        animationKey = null
    }
    return (eligibleArrival ?: animationKey).takeUnless { reducedMotion }
}

@Composable
private fun BotDeliveryDots(
    modifier: Modifier,
    progress: (() -> Float)? = null,
) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val settle = progress?.invoke() ?: 0f
        val dotRadius = MuseSpacing.xxs.toPx()
        val spacing = dotRadius * 3f * (1f - settle)
        repeat(DOT_COUNT) { dot ->
            drawCircle(
                color = color,
                radius = dotRadius,
                center = Offset(center.x + (dot - 1) * spacing, center.y),
                alpha = 1f - settle,
            )
        }
    }
}

@Composable
internal fun BotDeliveredFileIcon(
    animateFromWorking: Boolean,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = MuseMotion.isReducedMotion()
    var participated by rememberSaveable { mutableStateOf(false) }
    val animated = remember { Animatable(if (animateFromWorking && !reducedMotion && !participated) 0f else 1f) }
    val spec = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    LaunchedEffect(animateFromWorking, reducedMotion) {
        if (animateFromWorking && !reducedMotion && !participated) {
            participated = true
            animated.snapTo(0f)
            animated.animateTo(1f, spec)
        } else {
            animated.snapTo(1f)
        }
    }
    Box(modifier.size(MuseIconSizes.iconLarge), contentAlignment = Alignment.Center) {
        if (animated.isRunning || animateFromWorking) {
            BotDeliveryDots(modifier = Modifier.matchParentSize(), progress = { animated.value })
        }
        Icon(
            imageVector = MuseIcons.fileText,
            contentDescription = null,
            modifier = Modifier
                .size(MuseIconSizes.iconSmall)
                .graphicsLayer { alpha = animated.value },
        )
    }
}
