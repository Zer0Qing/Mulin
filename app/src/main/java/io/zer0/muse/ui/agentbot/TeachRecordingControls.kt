package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.semiLarge

@get:StringRes
internal val AgentTeachRecorder.State.recordingLabel: Int
    get() = when {
        limitReached -> R.string.automation_guard_limit
        paused -> R.string.automation_guard_paused
        manualOnly -> R.string.automation_guard_manual
        else -> R.string.agent_hub_teach_recording
    }

@Composable
internal fun TeachRecordingFinishDock(state: AgentTeachRecorder.State, onFinish: () -> Unit) {
    if (!state.recording) return
    Surface(
        modifier = Modifier.padding(horizontal = MusePaddings.screen).teachDockAppearance(),
        color = MaterialTheme.colorScheme.surface,
        shape = MuseShapes.semiLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Text(
                text = stringResource(state.recordingLabel, state.steps.size),
                style = MaterialTheme.typography.labelMedium,
            )
            TeachRecordingFinishButton(onFinish = onFinish)
        }
    }
}

@Composable
internal fun TeachRecordingSurface(recording: Boolean, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val targetColor = if (recording) colors.primaryContainer.copy(alpha = MuseAlpha.handle) else colors.surface
    val targetBorder = if (recording) colors.primary.copy(alpha = MuseAlpha.handle) else colors.outlineVariant
    val reducedMotion = MuseMotion.isReducedMotion()
    val spec = MuseMotion.tween<androidx.compose.ui.graphics.Color>(MuseAnimation.FAST_MS)
    val color by animateColorAsState(targetColor, spec, label = "teachRecordingSurface")
    val border by animateColorAsState(targetBorder, spec, label = "teachRecordingBorder")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = if (reducedMotion) targetColor else color,
        border = BorderStroke(MuseBorderWidth.hairline, if (reducedMotion) targetBorder else border),
        content = content,
    )
}

@Composable
private fun Modifier.teachDockAppearance(): Modifier {
    if (MuseMotion.isReducedMotion()) return this
    val opacity = remember { Animatable(0.65f) }
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_MS)
    LaunchedEffect(spec) { opacity.animateTo(1f, spec) }
    return graphicsLayer { alpha = opacity.value }
}

@Composable
internal fun TeachRecordingFinishButton(onFinish: () -> Unit) {
    MuseCapsuleButton(
        text = stringResource(R.string.agent_hub_teach_finish),
        onClick = onFinish,
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
        fillWidth = false,
        labelMaxLines = 2,
    )
}

@Composable
internal fun TeachDiscardConfirmation(onKeep: () -> Unit, onDiscard: () -> Unit) {
    MuseDialog(
        title = stringResource(R.string.settings_unsaved_changes_title),
        content = { Text(stringResource(R.string.settings_unsaved_changes_content)) },
        onDismissRequest = onKeep,
        dismissText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.settings_unsaved_discard),
        destructive = true,
        onConfirm = onDiscard,
    )
}
