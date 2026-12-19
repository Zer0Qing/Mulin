package io.zer0.muse.ui.common.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.pill
import java.text.NumberFormat
import io.zer0.muse.data.primaryLocale

@Composable
internal fun PendingImageNumber(index: Int, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.primaryLocale()
    val label = remember(locale, index) { NumberFormat.getIntegerInstance(locale).format(index + 1) }
    Surface(
        modifier = modifier.clearAndSetSemantics { },
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MuseShapes.pill,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = MusePaddings.tightGap),
        )
    }
}

private data class PendingPreviewMove(val before: List<String>, val destination: Int)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PendingImageOrderPreview(
    images: List<String>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onMove: ((List<String>, Int, Int) -> Boolean)?,
    imagesAreDataUris: Boolean = false,
    onAnnotate: ((String) -> Unit)? = null,
) {
    if (images.isEmpty()) return
    val models = remember(images, imagesAreDataUris) {
        if (imagesAreDataUris) images else chatImageModels(images)
    }
    val pager = rememberPagerState(initialPage = initialIndex.coerceIn(images.indices)) { images.size }
    var pendingMove by remember { mutableStateOf<PendingPreviewMove?>(null) }
    LaunchedEffect(images, pendingMove) {
        val move = pendingMove ?: return@LaunchedEffect
        if (images != move.before) {
            pager.scrollToPage(move.destination.coerceIn(images.indices))
            pendingMove = null
        }
    }

    FullScreenMediaViewer(
        images = models,
        initialIndex = initialIndex,
        onDismiss = onDismiss,
        pager = pager,
        bottomContent = if ((images.size > 1 && onMove != null) || onAnnotate != null) {
            { index, enabled ->
                val ready = enabled && pendingMove == null
                fun moveTo(destination: Int) {
                    if (onMove?.invoke(images, index, destination) == true) {
                        pendingMove = PendingPreviewMove(images, destination)
                    }
                }
                Surface(shape = MuseShapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Box(Modifier.padding(horizontal = MusePaddings.contentGap)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap, Alignment.CenterHorizontally),
                        ) {
                            if (images.size > 1 && onMove != null) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.deck_move_earlier),
                                    onClick = { moveTo(index - 1) },
                                    enabled = ready && index > 0 && images[index] != images[index - 1],
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    labelMaxLines = 2,
                                )
                                MuseCapsuleButton(
                                    text = stringResource(R.string.deck_move_later),
                                    onClick = { moveTo(index + 1) },
                                    enabled = ready && index < images.lastIndex && images[index] != images[index + 1],
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    labelMaxLines = 2,
                                )
                            }
                            if (onAnnotate != null) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.chat_annotation_title),
                                    onClick = { onAnnotate(images[index]) },
                                    enabled = ready,
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    labelMaxLines = 2,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
    )
}
