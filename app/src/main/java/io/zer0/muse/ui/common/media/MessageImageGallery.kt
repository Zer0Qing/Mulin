package io.zer0.muse.ui.common.media

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import io.zer0.muse.R
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MessageGallerySizes
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier

@Composable
internal fun MessageImageGallery(
    images: List<String>,
    outgoing: Boolean,
    onOpenImage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onSaveImage: ((Int) -> Unit)? = null,
    sendingMessageId: String? = null,
) {
    require(images.size > 1)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val edge = if (outgoing) Alignment.End else Alignment.Start
    val label = if (expanded) {
        stringResource(R.string.chat_image_gallery_collapse)
    } else {
        stringResource(R.string.chat_image_gallery_expand, images.size)
    }
    val labelStyle = MaterialTheme.typography.labelMedium
    val toggle: @Composable (Modifier) -> Unit = { actionModifier ->
        ImageGalleryToggle(label, { expanded = !expanded }, actionModifier, enabled)
    }
    val resizing = if (MuseMotion.isReducedMotion()) {
        Modifier
    } else {
        Modifier.animateContentSize(
            animationSpec = MuseMotion.spring(MuseSpringTier.STEADY),
            alignment = if (outgoing) Alignment.TopEnd else Alignment.TopStart,
        )
    }

    BoxWithConstraints(modifier.then(resizing)) {
        val gap = MessageGallerySizes.gridGap
        if (expanded) {
            val gridWidth = maxWidth.coerceAtMost(MessageGallerySizes.gridWidth)
            val columns = if (gridWidth >= MusePaddings.touchTarget * 2 + gap) 2 else 1
            val cellHeight = (gridWidth - gap * (columns - 1)) / columns +
                if (onSaveImage == null) Dp.Hairline else MuseIconSizes.touchTarget
            Column(
                modifier = Modifier.widthIn(max = gridWidth).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = edge,
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxWidth().heightIn(max = cellHeight * 2 + gap),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    items(images.size) { index ->
                        ExpandedGalleryImage(images, index, enabled, onOpenImage, onSaveImage)
                    }
                }
                toggle(Modifier)
            }
        } else {
            val layers = minOf(MessageGallerySizes.visibleLayers, images.size)
            val stackWidth = MessageGallerySizes.coverWidth + MessageGallerySizes.layerOffset * (layers - 1)
            val measured = rememberTextMeasurer().measure(label, style = labelStyle).size.width
            val actionWidth = with(LocalDensity.current) { measured.toDp() } + MusePaddings.tightGap * 2 + MuseSpacing.xxs
            val touchWidth = actionWidth.coerceAtLeast(MusePaddings.touchTarget)
            val cover: @Composable () -> Unit = {
                GalleryStack(
                    images, outgoing, layers, onOpenImage.takeIf { enabled }, Modifier.width(stackWidth), sendingMessageId,
                )
            }
            if (maxWidth >= stackWidth + gap + touchWidth) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (outgoing) toggle(Modifier.widthIn(min = MusePaddings.touchTarget))
                    cover()
                    if (!outgoing) toggle(Modifier.widthIn(min = MusePaddings.touchTarget))
                }
            } else {
                Column(horizontalAlignment = edge, verticalArrangement = Arrangement.spacedBy(gap)) {
                    cover()
                    toggle(Modifier.widthIn(min = MusePaddings.touchTarget))
                }
            }
        }
    }
}

@Composable
private fun ExpandedGalleryImage(
    images: List<String>,
    index: Int,
    enabled: Boolean,
    onOpenImage: (Int) -> Unit,
    onSaveImage: ((Int) -> Unit)?,
) {
    Column(horizontalAlignment = Alignment.End) {
        GalleryThumbnail(
            image = remember(images, index) { images[index] },
            label = stringResource(R.string.chat_image_page_cd, index + 1, images.size),
            onClick = { onOpenImage(index) }.takeIf { enabled },
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        if (onSaveImage != null) {
            MuseTactileButton(
                icon = MuseIcons.download,
                onClick = { onSaveImage(index) },
                enabled = enabled,
                contentDescription = stringResource(R.string.chat_save_image_cd),
                size = MuseIconSizes.touchTarget,
                iconSize = MuseIconSizes.iconSmall,
            )
        }
    }
}

@Composable
private fun GalleryStack(
    images: List<String>,
    outgoing: Boolean,
    layers: Int,
    onOpenImage: ((Int) -> Unit)?,
    modifier: Modifier,
    sendingMessageId: String?,
) {
    BoxWithConstraints(modifier) {
        if (maxWidth <= Dp.Hairline) return@BoxWithConstraints
        val offset = MessageGallerySizes.layerOffset.coerceAtMost(maxWidth / (layers * 4))
        val coverWidth = maxWidth - offset * (layers - 1)
        val aspect = MessageGallerySizes.coverAspect * (maxWidth / coverWidth)
        Box(Modifier.fillMaxWidth().aspectRatio(aspect)) {
            for (index in layers - 1 downTo 0) {
                val inset = offset * index
                val edgePadding = if (outgoing) Modifier.padding(start = inset) else Modifier.padding(end = inset)
                Box(
                    modifier = Modifier
                        .align(if (outgoing) Alignment.CenterStart else Alignment.CenterEnd)
                        .then(edgePadding)
                        .width(coverWidth)
                        .fillMaxSize()
                        .padding(vertical = inset),
                ) {
                    val arrival = photoSendArrival(sendingMessageId, index, images.size)
                    GalleryThumbnail(
                        image = remember(images, index) { images[index] },
                        label = if (index == 0) stringResource(R.string.chat_image_page_cd, 1, images.size) else null,
                        onClick = onOpenImage?.takeIf { index == 0 }?.let { open -> { open(0) } },
                        modifier = Modifier.fillMaxSize().then(arrival.modifier),
                        onImageReady = arrival.onImageReady,
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryThumbnail(
    image: String,
    label: String?,
    onClick: (() -> Unit)?,
    modifier: Modifier,
    onImageReady: ((IntSize) -> Unit)? = null,
) {
    val shape = MuseShapes.medium
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(MuseBorderWidth.thin, MaterialTheme.colorScheme.outlineVariant, shape)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    ) {
        SmartImage(
            model = image,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            onImageReady = onImageReady,
        )
    }
}
