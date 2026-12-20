package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.ui.navigation.MuseTransitions
import io.zer0.muse.ui.theme.MuseMotion

@Composable
internal fun ProviderEditorMotionHost(
    provider: ProviderConfig?,
    editor: @Composable (ProviderConfig) -> Unit,
    content: @Composable () -> Unit,
) {
    val direction = LocalLayoutDirection.current
    val reducedMotion = MuseMotion.isReducedMotion()
    val covered = provider != null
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
        // 编辑器可能持有凭据、返回处理器和独立弹窗。离开立即释放整棵输入树。
        AnimatedVisibility(
            visible = covered,
            enter = if (reducedMotion) EnterTransition.None else MuseTransitions.horizontalPushEnter(direction),
            exit = ExitTransition.None,
        ) {
            if (provider != null) key(provider.id) { editor(provider) }
        }
    }
}
