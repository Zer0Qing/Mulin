package io.zer0.muse.ui.speech

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject

@Composable
fun TtsControllerWidget(modifier: Modifier = Modifier, ttsManager: TtsManager = koinInject()) {
    val observed by ttsManager.playbackState.collectAsStateWithLifecycle()
    val state = observed
    val speed by ttsManager.readingSpeed.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    AnimatedVisibility(
        visible = state.isActive,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Surface(shape = MuseShapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(
                modifier = Modifier.padding(MuseSpacing.xs),
                horizontalAlignment = Alignment.End,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.status == PlaybackStatus.Preparing) {
                        Text(
                            text = stringResource(R.string.speech_read_aloud_preparing),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f, fill = false).padding(start = MuseSpacing.sm),
                        )
                    }
                    Box(
                        modifier = Modifier.size(MuseIconSizes.touchTarget),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.durationMs > 0L) {
                            CircularProgressIndicator(
                                progress = { state.progress },
                                modifier = Modifier.matchParentSize().padding(MuseSpacing.xs),
                                strokeWidth = MuseBorderWidth.thick,
                            )
                        }
                        ReadAloudToggle(state) { ttsManager.toggleReadAloud(state) }
                    }
                    MuseTactileButton(
                        icon = MuseIcons.stop,
                        contentDescription = stringResource(R.string.speech_stop_reading_cd),
                        onClick = { ttsManager.stopReadAloud(state) },
                    )
                    MuseTactileButton(
                        icon = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronUp,
                        contentDescription = stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                        onClick = { expanded = !expanded },
                    )
                }
                if (expanded) {
                    if (state.totalChunks > 1) {
                        Text(
                            text = stringResource(R.string.speech_read_aloud_chunk, state.currentChunkIndex + 1, state.totalChunks),
                            modifier = Modifier.padding(horizontal = MuseSpacing.sm),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                        MuseTactileButton(
                            icon = MuseIcons.chevronLeft,
                            contentDescription = stringResource(R.string.speech_previous_chunk_cd),
                            enabled = state.currentChunkIndex > 0,
                            onClick = { ttsManager.seekReadAloudChunk(state, -1) },
                        )
                        MuseTactileButton(
                            icon = MuseIcons.chevronRight,
                            contentDescription = stringResource(R.string.speech_next_chunk_cd),
                            enabled = state.currentChunkIndex + 1 < state.totalChunks,
                            onClick = { ttsManager.seekReadAloudChunk(state, 1) },
                        )
                        MuseTactileButton(
                            icon = MuseIcons.refresh,
                            contentDescription = stringResource(R.string.speech_seek_backward_5s_cd),
                            enabled = state.positionMs > 0L,
                            onClick = { ttsManager.seekReadAloud(state, -5_000, relative = true) },
                        )
                        MuseTactileButton(
                            icon = MuseIcons.forward,
                            contentDescription = stringResource(R.string.speech_seek_forward_5s_cd),
                            enabled = state.durationMs > state.positionMs,
                            onClick = { ttsManager.seekReadAloud(state, 5_000, relative = true) },
                        )
                        ReadAloudSpeedButton(speed) { ttsManager.cycleReadingSpeed(state) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReadAloudToggle(state: PlaybackState, onClick: () -> Unit) {
    val paused = state.status == PlaybackStatus.Paused
    MuseTactileButton(
        icon = if (paused) MuseIcons.play else MuseIcons.pause,
        contentDescription = stringResource(if (paused) R.string.speech_resume_cd else R.string.speech_pause_cd),
        onClick = onClick,
        enabled = state.isActive,
    )
}

@Composable
internal fun ReadAloudSpeedButton(speed: Float, onClick: () -> Unit) {
    val speedText = speed.toString()
    val description = stringResource(R.string.speech_playback_speed_cd, speedText)
    MuseCapsuleButton(
        text = "${speedText}x",
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description },
        fillWidth = false,
        size = MuseButtonSize.Compact,
        variant = IosCapsuleButtonVariant.Text,
    )
}
