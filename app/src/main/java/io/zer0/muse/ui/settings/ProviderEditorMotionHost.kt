package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.ui.navigation.MuseTransitions
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

@Composable
internal fun ProviderEditorMotionHost(
    provider: ProviderConfig?,
    editor: @Composable (ProviderConfig) -> Unit,
    content: @Composable () -> Unit,
) {
    val reducedMotion = MuseMotion.isReducedMotion()
    val transition = updateTransition(provider, label = "provider_editor")
    val covered = transition.currentState != null || provider != null
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().semantics { if (covered) hideFromAccessibility() }) { content() }
        if (covered) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent().changes.forEach { it.consume() }
                    }
                },
            )
        }
        transition.AnimatedContent(
            contentKey = { it?.id },
            transitionSpec = {
                val enter = when {
                    targetState == null -> EnterTransition.None
                    reducedMotion -> MuseMotion.fadeEnter(MuseAnimation.FAST_MS)
                    else -> MuseTransitions.horizontalPushEnter()
                }
                val exit = when {
                    initialState == null -> ExitTransition.None
                    reducedMotion -> MuseMotion.fadeExit(MuseAnimation.FAST_MS)
                    else -> MuseTransitions.horizontalPushPopExit()
                }
                (enter togetherWith exit).using(null)
            },
        ) { shown ->
            if (shown != null) editor(shown)
        }
    }
}
