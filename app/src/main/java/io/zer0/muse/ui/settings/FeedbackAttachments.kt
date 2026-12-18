package io.zer0.muse.ui.settings

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.feedback.AndroidFeedbackAttachmentStore
import io.zer0.muse.feedback.FeedbackAttachment
import io.zer0.muse.feedback.FeedbackAttachmentKind
import io.zer0.muse.feedback.feedbackLogExportPreview
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FeedbackAttachments(
    files: List<FeedbackAttachment>,
    invalidIds: Set<String>,
    store: AndroidFeedbackAttachmentStore,
    canAdd: Boolean,
    canAddImage: Boolean,
    onPickImage: () -> Unit,
    onAttachLog: () -> Unit,
    onPreview: (FeedbackAttachment) -> Unit,
    onRemove: (FeedbackAttachment) -> Unit,
    notice: String? = null,
    showMissingNotice: Boolean = true,
) {
    val log = files.firstOrNull { it.kind == FeedbackAttachmentKind.DEBUG_LOG }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.lg)) {
        FeedbackTextAction(
            label = stringResource(R.string.feedback_add_screenshot),
            onClick = onPickImage,
            modifier = Modifier.testTag("feedback-add-screenshot"),
            icon = MuseIcons.photoLibrary,
            enabled = canAdd && canAddImage,
        )
        if (log == null) {
            FeedbackTextAction(
                label = stringResource(R.string.feedback_add_debug_log),
                onClick = onAttachLog,
                modifier = Modifier.testTag("feedback-add-debug-log"),
                icon = MuseIcons.bug,
                enabled = canAdd,
            )
        }
    }
    if (notice != null) {
        Text(
            text = notice,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("feedback-attachment-notice").semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    val screenshots = files.filter { it.kind == FeedbackAttachmentKind.SCREENSHOT }
    if (screenshots.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            screenshots.forEachIndexed { index, file ->
                key(file.id) {
                    ScreenshotThumbnail(file, index + 1, store, file.id !in invalidIds, onPreview, onRemove)
                }
            }
        }
    }
    if (log != null) {
        LogAttachmentRow(log, log.id !in invalidIds, onPreview, onRemove)
    }
    if (showMissingNotice && invalidIds.isNotEmpty()) {
        Text(stringResource(R.string.feedback_attachment_missing), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun FeedbackTextAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(MuseIconSizes.iconSmall), tint = color)
        Text(label, color = color, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ScreenshotThumbnail(
    file: FeedbackAttachment,
    position: Int,
    store: AndroidFeedbackAttachmentStore,
    valid: Boolean,
    onPreview: (FeedbackAttachment) -> Unit,
    onRemove: (FeedbackAttachment) -> Unit,
) {
    val label = stringResource(R.string.feedback_screenshot_number, position)
    Box(Modifier.size(MusePaddings.previewThumb)) {
        Box(
            modifier = Modifier.fillMaxSize()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(enabled = valid, role = Role.Button) { onPreview(file) }
                .semantics { contentDescription = label }
                .testTag("feedback-screenshot-$position"),
            contentAlignment = Alignment.Center,
        ) {
            if (valid) {
                val bitmap = rememberScreenshot(file, store, MusePaddings.previewThumb)
                if (bitmap != null) {
                    Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    Icon(MuseIcons.photoLibrary, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Icon(MuseIcons.photoLibrary, null, tint = MaterialTheme.colorScheme.error)
            }
        }
        RemoveFeedbackAttachment(
            label = label,
            onRemove = { onRemove(file) },
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}

@Composable
private fun LogAttachmentRow(
    file: FeedbackAttachment,
    valid: Boolean,
    onPreview: (FeedbackAttachment) -> Unit,
    onRemove: (FeedbackAttachment) -> Unit,
) {
    val size = Formatter.formatShortFileSize(LocalContext.current, file.sizeBytes)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier.weight(1f)
                .clip(MaterialTheme.shapes.small)
                .clickable(enabled = valid, role = Role.Button) { onPreview(file) }
                .heightIn(min = MuseIconSizes.touchTarget)
                .testTag("feedback-debug-log"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Icon(MuseIcons.bug, null, Modifier.size(MuseIconSizes.iconSmall))
            Text(file.fileName, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(size, maxLines = 1, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RemoveFeedbackAttachment(file.fileName, onRemove = { onRemove(file) })
    }
}

@Composable
private fun RemoveFeedbackAttachment(label: String, onRemove: () -> Unit, modifier: Modifier = Modifier) {
    MuseTactileButton(
        icon = MuseIcons.x,
        onClick = onRemove,
        modifier = modifier,
        size = MuseIconSizes.touchTarget,
        visualSize = MuseIconSizes.controlTouch,
        iconSize = MuseIconSizes.iconSmall,
        container = MuseIconContainer.Neutral,
        contentDescription = stringResource(R.string.feedback_remove_attachment, label),
    )
}

@Composable
internal fun FeedbackPreview(
    file: FeedbackAttachment,
    store: AndroidFeedbackAttachmentStore,
    onClose: () -> Unit,
    onRemove: () -> Unit,
) {
    val isLog = file.kind == FeedbackAttachmentKind.DEBUG_LOG
    val targetPx = with(LocalDensity.current) { MusePaddings.dialogContentMaxHeight.roundToPx().coerceAtLeast(1) }
    val preview by produceState<AttachmentPreview>(AttachmentPreview.Loading, file.id, targetPx) {
        val bytes = store.readPreview(file)
        value = when {
            bytes == null -> AttachmentPreview.Unavailable
            isLog -> withContext(Dispatchers.Default) {
                AttachmentPreview.Log(feedbackLogExportPreview(bytes.decodeToString()).chunks)
            }
            else -> withContext(Dispatchers.Default) {
                decodeScreenshot(bytes, targetPx)?.let(AttachmentPreview::Photo) ?: AttachmentPreview.Unavailable
            }
        }
    }
    val title = if (isLog) file.fileName else stringResource(R.string.feedback_screenshot_preview)
    MuseDialog(
        onDismissRequest = onClose,
        title = title,
        content = {
            when (val result = preview) {
                AttachmentPreview.Loading -> Text(stringResource(R.string.feedback_preview_loading))
                AttachmentPreview.Unavailable -> Text(stringResource(R.string.feedback_preview_unavailable))
                is AttachmentPreview.Photo -> Image(
                    bitmap = result.bitmap,
                    contentDescription = title,
                    modifier = Modifier.fillMaxWidth().heightIn(max = MusePaddings.dialogContentMaxHeight),
                    contentScale = ContentScale.Fit,
                )
                is AttachmentPreview.Log -> LogPreview(result.chunks)
            }
        },
        confirmText = stringResource(R.string.feedback_remove),
        onConfirm = onRemove,
        destructive = true,
        dismissText = stringResource(R.string.feedback_close),
        onDismiss = onClose,
        scrollContent = !isLog,
    )
}

@Composable
private fun LogPreview(chunks: List<String>) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = MusePaddings.dialogContentMaxHeight)
            .testTag("feedback-log-preview"),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        item {
            Text(stringResource(R.string.feedback_debug_preview_note), style = MaterialTheme.typography.bodySmall)
        }
        items(chunks) { chunk ->
            SelectionContainer {
                Text(chunk.removeSuffix("\n"), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun rememberScreenshot(
    file: FeedbackAttachment,
    store: AndroidFeedbackAttachmentStore,
    size: Dp,
): ImageBitmap? {
    val target = with(LocalDensity.current) { size.roundToPx().coerceAtLeast(1) }
    val bitmap by produceState<ImageBitmap?>(null, file.id, target) {
        val bytes = store.readPreview(file)
        value = bytes?.let { withContext(Dispatchers.Default) { decodeScreenshot(it, target) } }
    }
    return bitmap
}

private fun decodeScreenshot(bytes: ByteArray, targetPx: Int): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    val largest = maxOf(options.outWidth, options.outHeight)
    var sample = 1
    while (largest / sample > targetPx) sample *= 2
    options.inSampleSize = sample
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
}

private sealed interface AttachmentPreview {
    data object Loading : AttachmentPreview
    data object Unavailable : AttachmentPreview
    data class Photo(val bitmap: ImageBitmap) : AttachmentPreview
    data class Log(val chunks: List<String>) : AttachmentPreview
}
