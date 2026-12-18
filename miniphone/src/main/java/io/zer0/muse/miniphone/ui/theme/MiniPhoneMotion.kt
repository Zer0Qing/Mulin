package io.zer0.muse.miniphone.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState

internal val LocalMiniPhoneMotionEnabled = compositionLocalOf { true }

@Composable
internal fun miniPhoneMotionEnabled(): Boolean = LocalMiniPhoneMotionEnabled.current

@Composable
internal fun miniPhoneFeedbackProgress(active: Boolean): State<Float> {
    val target = if (active) 1f else 0f
    return if (miniPhoneMotionEnabled()) {
        animateFloatAsState(target, miniPhoneFeedbackSpec(), label = "MiniPhone feedback")
    } else {
        rememberUpdatedState(target)
    }
}

// Compose 的动画协程会应用系统倍率，规格保留主题原始节奏。
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun miniPhoneFeedbackSpec(): FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.fastEffectsSpec()

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun miniPhonePageSpec(): FiniteAnimationSpec<Float> = MaterialTheme.motionScheme.defaultEffectsSpec()
