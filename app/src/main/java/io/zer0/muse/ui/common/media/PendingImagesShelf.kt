package io.zer0.muse.ui.common.media

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MessageGallerySizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun PendingImagesShelf(
    images: List<String>,
    onPreview: (Int) -> Unit,
    onRemove: ((Int) -> Unit)?,
    modifier: Modifier = Modifier,
    imagesAreDataUris: Boolean = false,
    isAnnotated: ((String) -> Boolean)? = null,
    sendLabel: (@Composable (Int) -> String?)? = null,
) {
    if (images.isEmpty()) return
    val multiple = images.size > 1
    var expanded by rememberSaveable(multiple) { mutableStateOf(false) }
    var showGalleryDialog by rememberSaveable(multiple) { mutableStateOf(false) }
    val thumbnail = MusePaddings.previewThumb
    val touchTarget = MusePaddings.touchTarget
    val gap = MessageGallerySizes.gridGap
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val handoff = LocalPhotoSendHandoff.current
    val keys = remember(images) {
        val occurrences = mutableMapOf<Int, Int>()
        images.map { image ->
            val hash = image.hashCode()
            val occurrence = occurrences.getOrDefault(hash, 0)
            occurrences[hash] = occurrence + 1
            "$hash:$occurrence"
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // History scrolls underneath floating composers. Keep the shelf opaque and absorb taps in its gaps.
        Surface(
            modifier = Modifier.matchParentSize(),
            shape = MuseShapes.medium,
            color = MaterialTheme.colorScheme.surface,
        ) {}
        // Leave room for the editor and pin the collapse action outside the scrolling viewport.
        val compact = imeVisible || maxHeight < thumbnail * 3 || maxWidth < thumbnail + touchTarget
        val canExpandInline = maxHeight >= touchTarget * 4 && maxWidth >= touchTarget * 2
        LaunchedEffect(canExpandInline) { if (!canExpandInline) expanded = false }
        val expandedInline = expanded && canExpandInline
        val tileSize = if (compact) touchTarget else thumbnail
        val tile: @Composable (Int, Dp, PhotoSendHandoff?) -> Unit = { index, size, motion ->
            val image = images[index]
            val annotated = remember(image, isAnnotated) { isAnnotated?.invoke(image) == true }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PendingImageTile(
                    image = image,
                    index = index,
                    multiple = multiple,
                    annotated = annotated,
                    imagesAreDataUris = imagesAreDataUris,
                    size = size,
                    handoff = motion,
                    onPreview = {
                        showGalleryDialog = false
                        onPreview(index)
                    },
                    onRemove = onRemove?.let { remove -> { remove(index) } },
                )
                sendLabel?.invoke(index)?.let { caption ->
                    Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            if (expandedInline) {
                val gridMaxHeight = if (compact) {
                    touchTarget
                } else {
                    (this@BoxWithConstraints.maxHeight / 3).coerceIn(
                        thumbnail,
                        thumbnail * 2 + gap,
                    )
                }
                PendingImagesGrid(keys, tileSize + touchTarget, gridMaxHeight) { index -> tile(index, tileSize, handoff) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(images.size, key = keys::get) { index -> tile(index, tileSize, handoff) }
                    }
                    if (multiple) {
                        MuseTactileButton(
                            icon = MuseIcons.chevronDown,
                            contentDescription = stringResource(R.string.chat_image_gallery_expand, images.size),
                            onClick = {
                                if (canExpandInline) expanded = true else showGalleryDialog = true
                            },
                        )
                    }
                }
            }
            if (expandedInline) {
                ImageGalleryToggle(
                    label = stringResource(R.string.chat_image_gallery_collapse),
                    onClick = { expanded = false },
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }
        if (showGalleryDialog) {
            MuseDialog(
                onDismissRequest = { showGalleryDialog = false },
                dismissText = stringResource(R.string.chat_image_gallery_collapse),
                scrollContent = false,
                content = {
                    PendingImagesGrid(keys, touchTarget * 2, MessageGallerySizes.gridWidth) { index -> tile(index, touchTarget, null) }
                },
            )
        }
    }
}

@Composable
private fun PendingImagesGrid(keys: List<String>, cellWidth: Dp, maxHeight: Dp, tile: @Composable (Int) -> Unit) {
    val gap = MessageGallerySizes.gridGap
    LazyVerticalGrid(
        columns = GridCells.Adaptive(cellWidth),
        modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(keys.size, key = keys::get) { index -> tile(index) }
    }
}

@Composable
private fun PendingImageTile(
    image: String,
    index: Int,
    multiple: Boolean,
    annotated: Boolean,
    imagesAreDataUris: Boolean,
    size: Dp,
    handoff: PhotoSendHandoff?,
    onPreview: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val label = stringResource(R.string.chat_pending_image_cd, index + 1)
    val model = remember(image, imagesAreDataUris) {
        if (imagesAreDataUris) image else "data:image/jpeg;base64,$image"
    }
    val photoOrigin = if (handoff == null || index >= PHOTO_HANDOFF_LIMIT) {
        Modifier
    } else {
        val source = remember(image, model) { PhotoSendSource(image, model) }
        DisposableEffect(handoff, index, source) {
            handoff.sources[index] = source
            onDispose {
                source.coordinates = null
                if (handoff.sources[index] === source) handoff.sources.remove(index)
            }
        }
        Modifier.onGloballyPositioned { source.coordinates = it }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(size)
                .then(photoOrigin)
                .clip(MuseShapes.medium)
                .clickable(role = Role.Button, onClick = onPreview)
                .semantics { contentDescription = label },
        ) {
            SmartImage(model = model, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            if (multiple) {
                PendingImageNumber(index, Modifier.align(Alignment.TopStart).padding(MusePaddings.tinyGap))
            }
            if (annotated) {
                Text(
                    text = stringResource(R.string.chat_annotation_copy),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = MuseSpacing.xs),
                )
            }
        }
        if (onRemove != null) {
            // A separate slot keeps the full remove target outside the clickable preview.
            AttachmentRemoveButton(stringResource(R.string.chat_remove_image_cd), onRemove)
        }
    }
}
