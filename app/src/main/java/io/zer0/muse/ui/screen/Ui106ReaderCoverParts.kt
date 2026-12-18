package io.zer0.muse.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import io.zer0.muse.R
import io.zer0.muse.data.cover.CoverItem
import io.zer0.muse.data.cover.CoverLibraryRepository
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Ui106ReaderCoverTile(
    cover: CoverItem,
    repo: CoverLibraryRepository,
    isSelected: Boolean?,
    isCurrent: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onPreview: () -> Unit,
    onDelete: () -> Unit,
) {
    val image by ui106ReaderCoverFile(cover, repo)
    val accent = MaterialTheme.accentColors.accent
    val colors = MaterialTheme.colorScheme
    val deleteLabel = stringResource(R.string.cover_delete)
    Surface(
        shape = MuseShapes.small,
        color = colors.surface,
        border = BorderStroke(
            if (isSelected == true) MuseBorderWidth.thick else MuseBorderWidth.hairline,
            if (isSelected == true) accent else colors.outlineVariant,
        ),
    ) {
        Box {
            Column(
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onLongClickLabel = deleteLabel,
                        onLongClick = onDelete,
                        onClick = onClick,
                    )
                    .semantics {
                        contentDescription = cover.fileName
                        if (isSelected != null) selected = isSelected
                    },
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().aspectRatio(8f / 5f).heightIn(min = MuseIconSizes.touchTarget),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(color = colors.surfaceContainer, modifier = Modifier.fillMaxSize()) {}
                    Icon(MuseIcons.image, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(MuseIconSizes.icon))
                    (image as? Ui106ReaderCoverImage.Ready)?.let { ready ->
                        AsyncImage(
                            model = ready.file,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    ) {
                        Text(
                            cover.fileName,
                            modifier = Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isCurrent) {
                            Text(
                                stringResource(R.string.ui106_reader_cover_current),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                    if (isSelected == true) {
                        Icon(MuseIcons.check, null, tint = accent, modifier = Modifier.size(MuseIconSizes.iconSmall))
                    }
                }
            }
            MuseTopBarMenu(
                items = listOf(
                    MuseFloatingActionItem(
                        "previewCover",
                        MuseIcons.image,
                        stringResource(R.string.ui106_reader_cover_preview),
                        onClick = onPreview,
                    ),
                    MuseFloatingActionItem(
                        "deleteCover",
                        MuseIcons.trash,
                        deleteLabel,
                        destructive = true,
                        onClick = onDelete,
                    ),
                ),
                contentDescription = stringResource(R.string.ui106_reader_cover_options, cover.fileName),
                modifier = Modifier.align(Alignment.TopEnd),
                enabled = enabled,
            )
        }
    }
}

@Composable
internal fun Ui106ReaderCoverPreview(cover: CoverItem, repo: CoverLibraryRepository) {
    val image by ui106ReaderCoverFile(cover, repo)
    var failed by remember(cover.id) { mutableStateOf(false) }
    when (val current = image) {
        Ui106ReaderCoverImage.Loading -> MuseLoadingState()
        Ui106ReaderCoverImage.Missing -> Ui106ReaderMissingCover()
        is Ui106ReaderCoverImage.Ready -> if (failed) {
            Ui106ReaderMissingCover()
        } else {
            AsyncImage(
                model = current.file,
                contentDescription = null,
                modifier = Modifier.fillMaxWidth().heightIn(
                    min = MusePaddings.previewThumb,
                    max = MusePaddings.dialogContentMaxHeight,
                ),
                contentScale = ContentScale.Fit,
                onError = { failed = true },
            )
        }
    }
}

@Composable
private fun Ui106ReaderMissingCover() {
    Text(stringResource(R.string.knowledge_cover_image_missing), color = MaterialTheme.colorScheme.error)
}

private sealed interface Ui106ReaderCoverImage {
    data object Loading : Ui106ReaderCoverImage
    data object Missing : Ui106ReaderCoverImage
    data class Ready(val file: File) : Ui106ReaderCoverImage
}

@Composable
private fun ui106ReaderCoverFile(cover: CoverItem, repo: CoverLibraryRepository) =
    produceState<Ui106ReaderCoverImage>(Ui106ReaderCoverImage.Loading, cover, repo) {
        val file = withContext(Dispatchers.IO) { repo.getCoverFile(cover) }
        value = if (file == null) Ui106ReaderCoverImage.Missing else Ui106ReaderCoverImage.Ready(file)
    }
