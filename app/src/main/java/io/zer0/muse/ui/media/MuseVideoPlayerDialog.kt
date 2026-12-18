package io.zer0.muse.ui.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaArtifactDetail
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.Date
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private val videoPreviewSchemes = setOf("file", "content", "http", "https", "data")

@OptIn(UnstableApi::class)
@Composable
fun MuseVideoPlayerDialog(
    videoUri: String,
    promptSummary: String? = null,
    artifactDetail: MediaArtifactDetail? = null,
    onDismiss: () -> Unit,
    storage: MediaAssetStorage = koinInject(),
    isFavorite: Boolean? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onSaveCopy: (() -> Unit)? = null,
    reviewBytes: ByteArray? = null,
    onReuse: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val publicWrite = rememberPublicMediaWrite()
    val source = remember(videoUri) { videoSourceUri(videoUri) }
    val sourceScheme = source.scheme?.lowercase()
    val canRetry = reviewBytes == null && sourceScheme in videoPreviewSchemes
    var attempt by remember(videoUri, reviewBytes) { mutableIntStateOf(0) }
    var preparedUri by remember(videoUri, reviewBytes, attempt) { mutableStateOf<Uri?>(null) }
    var preparationFailed by remember(videoUri, reviewBytes, attempt) { mutableStateOf(false) }
    var playbackFailed by remember(videoUri, reviewBytes, attempt) { mutableStateOf(false) }
    var exporting by remember(videoUri, reviewBytes) { mutableStateOf(false) }

    LaunchedEffect(videoUri, reviewBytes, storage, attempt) {
        if (reviewBytes != null) return@LaunchedEffect
        val resolved = when (sourceScheme) {
            "file", "data" -> storage.prepareVideoFile(source)?.let(Uri::fromFile)
            "content", "http", "https" -> source
            else -> null
        }
        preparedUri = resolved
        preparationFailed = resolved == null
    }

    fun export(block: suspend (Uri) -> Unit) {
        val uri = preparedUri ?: return
        if (exporting) return
        exporting = true
        scope.launch {
            try {
                block(uri)
            } finally {
                exporting = false
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        onClick = onDismiss,
                        contentDescription = stringResource(R.string.common_close),
                    )
                    Text(
                        text = stringResource(R.string.media_studio_player_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = MuseSpacing.xs),
                    )
                    if (reviewBytes == null) {
                        if (exporting) {
                            Box(Modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                                MuseSpinner()
                            }
                        } else {
                            MuseTactileButton(
                                icon = MuseIcons.download,
                                onClick = onSaveCopy ?: { publicWrite { export { saveVideoToGallery(context, storage, it) } } },
                                contentDescription = stringResource(
                                    if (onSaveCopy == null) R.string.media_studio_save_to_gallery else R.string.workspace_export,
                                ),
                                enabled = onSaveCopy != null || preparedUri != null,
                            )
                        }
                        MuseTactileButton(
                            icon = MuseIcons.share,
                            onClick = { export { shareVideo(context, storage, it) } },
                            contentDescription = stringResource(R.string.common_share),
                            enabled = preparedUri != null && !exporting,
                        )
                        VideoPlayerMoreMenu(
                            isFavorite = isFavorite,
                            onToggleFavorite = onToggleFavorite,
                            onDelete = onDelete,
                            onReuse = onReuse,
                            onOpenExternally = preparedUri?.let { uri -> { openVideoExternally(context, uri) } },
                        )
                    }
                }

                // Outside the player view so captions and app actions cannot cover Media3 controls.
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val uri = preparedUri
                    when {
                        preparationFailed || playbackFailed -> VideoPlaybackStatus(
                            message = stringResource(
                                if (preparationFailed && sourceScheme == "file") {
                                    R.string.media_local_file_unavailable
                                } else {
                                    R.string.media_studio_video_prepare_failed
                                },
                            ),
                            onRetry = if (canRetry) ({ attempt++ }) else null,
                        )
                        uri != null || reviewBytes != null -> ActiveVideoPlayback(
                            uri = uri,
                            reviewBytes = reviewBytes,
                            onFailure = { playbackFailed = true },
                        )
                        else -> VideoPlaybackStatus(message = stringResource(R.string.media_studio_preview_loading), loading = true)
                    }
                }
                if (!promptSummary.isNullOrBlank()) {
                    Text(
                        text = promptSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                    )
                }
                artifactDetail?.let { detail ->
                    // H69：视频与图片共用同一组详情行（参数、源文件、存储位置、生成时间）。
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = detail.parameterSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = detail.sourceDescription,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = detail.storageLocation,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (detail.generatedAtMs > 0L) {
                            val generatedAt = remember(detail.generatedAtMs) {
                                MuseDateFormats.dateTimeShort().format(Date(detail.generatedAtMs))
                            }
                            Text(
                                text = generatedAt,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun ActiveVideoPlayback(uri: Uri?, reviewBytes: ByteArray?, onFailure: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember(context, uri, reviewBytes) {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = if (reviewBytes == null) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        }
    }
    var startedPlayback by remember(player) { mutableStateOf(false) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Logger.w("MuseVideoPlayerDialog", "Video playback failed: ${error.errorCodeName}")
                onFailure()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && !startedPlayback) {
                startedPlayback = true
                player.play()
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                player.pause()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(player, uri, reviewBytes) {
        if (reviewBytes != null) {
            val item = MediaItem.Builder().setUri("memory:///review.mp4").setMimeType(MimeTypes.VIDEO_MP4).build()
            player.setMediaSource(ProgressiveMediaSource.Factory { ByteArrayDataSource(reviewBytes) }.createMediaSource(item))
        } else {
            player.setMediaItem(MediaItem.fromUri(requireNotNull(uri)))
        }
        player.prepare()
    }
    AndroidView(
        factory = { PlayerView(it).apply { setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING) } },
        update = { view -> if (view.player !== player) view.player = player },
        onRelease = { it.player = null },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun VideoPlaybackStatus(message: String, loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()).padding(MuseSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        if (loading) MuseSpinner()
        Text(
            text = message,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onRetry != null) {
            MuseCapsuleButton(
                text = stringResource(R.string.common_retry),
                onClick = onRetry,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
            )
        }
    }
}

@Composable
private fun VideoPlayerMoreMenu(
    isFavorite: Boolean?,
    onToggleFavorite: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onOpenExternally: (() -> Unit)?,
    onReuse: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            onClick = { expanded = true },
            contentDescription = stringResource(R.string.action_more),
            enabled = onOpenExternally != null || onDelete != null || onReuse != null || (isFavorite != null && onToggleFavorite != null),
        )
        if (expanded) {
            val errorColor = MaterialTheme.colorScheme.error
            val openExternalLabel = stringResource(R.string.media_studio_open_external_player)
            val favoriteLabel = if (isFavorite != null) {
                stringResource(if (isFavorite) R.string.chat_favorite_remove else R.string.chat_favorite_add)
            } else {
                ""
            }
            val reuseLabel = stringResource(R.string.media_studio_create_again)
            val deleteLabel = stringResource(R.string.media_studio_delete_asset_cd)
            val menuItems = buildList {
                add(
                    MuseFloatingActionItem(
                        key = "open_external",
                        icon = MuseIcons.externalLink,
                        label = openExternalLabel,
                        enabled = onOpenExternally != null,
                        onClick = {
                            expanded = false
                            onOpenExternally?.invoke()
                        },
                    ),
                )
                if (isFavorite != null && onToggleFavorite != null) {
                    add(
                        MuseFloatingActionItem(
                            key = "favorite",
                            icon = MuseIcons.star,
                            label = favoriteLabel,
                            checked = isFavorite,
                            onClick = {
                                expanded = false
                                onToggleFavorite()
                            },
                        ),
                    )
                }
                if (onReuse != null) {
                    add(
                        MuseFloatingActionItem(
                            key = "reuse",
                            icon = MuseIcons.wand,
                            label = reuseLabel,
                            onClick = {
                                expanded = false
                                onReuse()
                            },
                        ),
                    )
                }
                if (onDelete != null) {
                    add(
                        MuseFloatingActionItem(
                            key = "delete",
                            icon = MuseIcons.trash,
                            label = deleteLabel,
                            tint = errorColor,
                            onClick = {
                                expanded = false
                                onDelete()
                            },
                        ),
                    )
                }
            }
            MuseFloatingActionMenu(
                items = menuItems,
                onDismiss = { expanded = false },
            )
        }
    }
}
