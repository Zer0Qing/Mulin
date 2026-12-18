package io.zer0.muse.ui.workspace

import android.content.ContentResolver
import android.text.format.DateUtils
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoicePlaybackController
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.workspace.WorkspaceAudioReading
import io.zer0.muse.workspace.WorkspaceAudioSource
import io.zer0.muse.workspace.WorkspaceAudioStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import org.koin.compose.koinInject

@OptIn(UnstableApi::class)
@Composable
internal fun WorkspaceAudioPreview(
    fileName: String,
    source: WorkspaceAudioSource,
    onDismiss: () -> Unit,
    onSaveCopy: (() -> Unit)?,
    startAtMs: Long? = null,
) {
    val context = LocalContext.current
    val uri = source.uri
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val voice: VoicePlaybackController = koinInject()
    val tts: TtsManager = koinInject()
    val player = remember(context, uri) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }
    var playbackState by remember(player) { mutableStateOf(Player.STATE_IDLE) }
    var playing by remember(player) { mutableStateOf(false) }
    var playRequested by remember(player) { mutableStateOf(false) }
    var failed by remember(player) { mutableStateOf(false) }
    var timestampUnavailable by remember(player) { mutableStateOf(false) }
    var position by remember(player) { mutableStateOf(0L) }
    var duration by remember(player) { mutableStateOf(0L) }
    var seekable by remember(player) { mutableStateOf(false) }
    var dragging by remember(player) { mutableStateOf<Float?>(null) }
    var restoredPosition by remember(player) { mutableStateOf(false) }
    var interacted by remember(player) { mutableStateOf(false) }
    var previousCheckpoint by remember(player) { mutableStateOf<Long?>(null) }
    var chapterPosition by rememberSaveable(source.identity) { mutableStateOf<Long?>(null) }
    var showTranscript by rememberSaveable(source.identity) { mutableStateOf(false) }
    val store = remember(context.applicationContext) { WorkspaceAudioStore(context.applicationContext) }
    val generation = remember(source.identity, player) { ProcessWriteGate.generation }
    val readingFlow = remember(store, source.identity) {
        store.observe(source.identity).catch {
            Logger.w("WorkspaceAudio", "Could not read audio progress", it)
            emit(WorkspaceAudioReading())
        }
    }
    val reading by readingFlow.collectAsStateWithLifecycle(initialValue = null)

    fun checkpoint() {
        if (!interacted || failed || !seekable || duration <= 0) return
        val completed = player.playbackState == Player.STATE_ENDED
        val savePosition = if (completed) 0L else player.currentPosition
        if (savePosition == previousCheckpoint) return
        previousCheckpoint = savePosition
        store.checkpoint(source.identity, savePosition, duration, completed, generation)
    }

    fun seek(timeMs: Long) {
        interacted = true
        player.seekTo(timeMs)
        checkpoint()
    }

    fun play() {
        interacted = true
        voice.stop()
        tts.stop()
        player.play()
    }

    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onEvents(current: Player, events: Player.Events) {
                playbackState = current.playbackState
                playing = current.isPlaying
                playRequested = current.playWhenReady
                duration = current.duration.coerceAtLeast(0L)
                position = current.currentPosition.coerceAtLeast(0L)
                seekable = current.isCurrentMediaItemSeekable
                if (events.contains(Player.EVENT_POSITION_DISCONTINUITY) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !playing)
                ) {
                    checkpoint()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Logger.w("WorkspaceAudioPreview", "音频播放失败: ${error.errorCodeName}")
                failed = true
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                player.pause()
                checkpoint()
            }
        }
        lifecycle.addObserver(observer)
        player.addListener(listener)
        if (uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE) {
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
        } else {
            failed = true
        }
        onDispose {
            checkpoint()
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, reading, duration, seekable) {
        val saved = reading ?: return@LaunchedEffect
        if (restoredPosition || !seekable || duration <= 0L || failed) return@LaunchedEffect
        val requestedTime = startAtMs?.takeIf { it in 0 until duration }
        timestampUnavailable = startAtMs != null && requestedTime == null
        if (!interacted) {
            val start = saved.startAt(duration, requestedTime)
            if (start > 0L) player.seekTo(start)
            if (requestedTime != null) play()
        }
        restoredPosition = true
    }

    LaunchedEffect(player, playing) {
        if (!playing) return@LaunchedEffect
        var ticks = 0
        while (isActive) {
            position = player.currentPosition.coerceAtLeast(0L)
            if (++ticks % 20 == 0) checkpoint()
            delay(250L)
        }
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = fileName,
        content = {
            when {
                failed -> Text(
                    text = stringResource(R.string.workspace_audio_preview_failed),
                    style = MaterialTheme.typography.bodyMedium,
                )
                playbackState == Player.STATE_IDLE || (playbackState == Player.STATE_BUFFERING && duration == 0L) ->
                    MuseSpinner(size = MuseIconSizes.iconMedium)
                else -> Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    if (timestampUnavailable || (startAtMs != null && playbackState == Player.STATE_READY && (!seekable || duration <= 0L))) {
                        Text(stringResource(R.string.workspace_audio_timestamp_unavailable), style = MaterialTheme.typography.bodySmall)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        val canPause = playRequested && playbackState != Player.STATE_ENDED
                        MuseTactileButton(
                            icon = if (canPause) MuseIcons.pause else MuseIcons.play,
                            contentDescription = stringResource(
                                if (canPause) R.string.workspace_audio_preview_pause else R.string.workspace_audio_preview_play,
                            ),
                            enabled = !seekable || duration <= 0L || restoredPosition,
                            onClick = {
                                if (canPause) {
                                    player.pause()
                                } else {
                                    if (playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
                                    play()
                                }
                            },
                        )
                        val displayedPosition = dragging?.let { (it * duration).toLong() } ?: position
                        Text(
                            text = DateUtils.formatElapsedTime(displayedPosition / 1000),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                        if (duration > 0L) {
                            Text(
                                text = DateUtils.formatElapsedTime(duration / 1000),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    if (duration > 0L && seekable && restoredPosition) {
                        MuseSlider(
                            accessibilityLabel = stringResource(R.string.access_playback),
                            accessibilityValue = DateUtils.formatElapsedTime(
                                (dragging?.let { (it * duration).toLong() } ?: position) / 1000,
                            ),
                            value = dragging ?: (position.toDouble() / duration).toFloat().coerceIn(0f, 1f),
                            onValueChange = { dragging = it },
                            showValueLabel = false,
                            valueFormatter = { DateUtils.formatElapsedTime((it * duration / 1000).toLong()) },
                            onValueChangeFinished = {
                                dragging?.let { seek((it * duration).toLong()) }
                                dragging = null
                            },
                        )
                        WorkspaceAudioActions(
                            fileName = fileName,
                            source = source,
                            capturePosition = { player.currentPosition.coerceIn(0L, duration - 1) },
                            generation = generation,
                            reading = reading ?: WorkspaceAudioReading(),
                            onShowChapters = { time ->
                                player.pause()
                                chapterPosition = time
                            },
                            onOpeningInbox = player::pause,
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.recording_transcript_title),
                        variant = IosCapsuleButtonVariant.Secondary,
                        onClick = {
                            player.pause()
                            showTranscript = true
                        },
                    )
                }
            }
        },
        confirmText = stringResource(R.string.workspace_export),
        onConfirm = onSaveCopy,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
    )
    val chapterTime = chapterPosition
    if (chapterTime != null && duration > 0L && seekable && restoredPosition && !failed) {
        WorkspaceAudioChapterDialog(
            store = store,
            source = source,
            reading = reading ?: WorkspaceAudioReading(),
            positionMs = chapterTime,
            durationMs = duration,
            generation = generation,
            onPlayFrom = {
                seek(it)
                play()
                chapterPosition = null
            },
            onDismiss = { chapterPosition = null },
        )
    }
    if (showTranscript) {
        WorkspaceAudioTranscriptDialog(
            source = source,
            generation = generation,
            onPlayFrom = if (seekable && restoredPosition && duration > 0L && !failed) {
                { time ->
                    seek(time.coerceIn(0L, duration - 1L))
                    play()
                    showTranscript = false
                }
            } else {
                null
            },
            onDismiss = { showTranscript = false },
        )
    }
}
