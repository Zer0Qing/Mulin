package io.zer0.muse.ui.common.media

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

@Composable
internal fun FullScreenMediaViewer(
    images: List<String?>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onSaveImage: ((index: Int, imageUri: String) -> Unit)? = null,
    onShareImage: ((index: Int, imageUri: String) -> Unit)? = null,
    headerExtra: (@Composable (index: Int, actionsEnabled: Boolean) -> Unit)? = null,
    bottomContent: (@Composable (index: Int, actionsEnabled: Boolean) -> Unit)? = null,
    pageKey: ((index: Int) -> String)? = null,
    onPageSettled: ((index: Int) -> Unit)? = null,
    pager: PagerState? = null,
    emptyPage: (@Composable (index: Int) -> Unit)? = null,
) {
    if (images.isEmpty()) return
    val pagerState = pager ?: rememberPagerState(initialPage = initialIndex.coerceIn(0, images.lastIndex)) { images.size }
    val currentIndex = pagerState.settledPage.coerceIn(0, images.lastIndex)
    val currentImage = remember(images, currentIndex) { images[currentIndex] }
    val currentPageKey = pageKey?.invoke(currentIndex)
    if (onPageSettled != null) {
        LaunchedEffect(currentIndex, currentPageKey) { onPageSettled(currentIndex) }
    }
    var showChrome by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(currentIndex, currentPageKey, currentImage == null) {
        if (currentImage == null) showChrome = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Box(
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim),
            contentAlignment = Alignment.Center,
        ) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), key = pageKey) { page ->
                val model = remember(images, page) { images.getOrNull(page) }
                if (model != null) {
                    ZoomableImage(
                        model = model,
                        active = page == currentIndex && !pagerState.isScrollInProgress,
                        contentDescription = stringResource(R.string.chat_image_page_cd, page + 1, images.size),
                        onSingleTap = { showChrome = !showChrome },
                        onPreviewError = { if (page == currentIndex) showChrome = true },
                    )
                } else if (emptyPage != null) {
                    emptyPage(page)
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ImagePreviewStatus() }
                }
            }

            if (showChrome) {
                // Controls keep the last settled page until the gesture commits to a new image.
                val actionsEnabled = !pagerState.isScrollInProgress
                ImagePreviewHeader(
                    page = currentIndex,
                    pageCount = images.size,
                    onDismiss = onDismiss,
                    extra = headerExtra?.let { content -> { content(currentIndex, actionsEnabled) } },
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                if (onShareImage != null || onSaveImage != null || bottomContent != null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                            .navigationBarsPadding()
                            .padding(horizontal = MusePaddings.itemGap, vertical = MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        if (onShareImage != null || onSaveImage != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.End),
                            ) {
                                if (onShareImage != null) {
                                    ImagePreviewIconButton(
                                        icon = MuseIcons.share,
                                        label = stringResource(R.string.common_share),
                                        enabled = actionsEnabled && currentImage != null,
                                        onClick = { currentImage?.let { onShareImage(currentIndex, it) } },
                                    )
                                }
                                if (onSaveImage != null) {
                                    ImagePreviewIconButton(
                                        icon = MuseIcons.download,
                                        label = stringResource(R.string.chat_save_image_cd),
                                        enabled = actionsEnabled && currentImage != null,
                                        onClick = { currentImage?.let { onSaveImage(currentIndex, it) } },
                                    )
                                }
                            }
                        }
                        bottomContent?.invoke(currentIndex, actionsEnabled)
                    }
                }
            }
        }
    }
}

@Composable
private fun ImagePreviewHeader(page: Int, pageCount: Int, onDismiss: () -> Unit, extra: (@Composable () -> Unit)?, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding()
            .padding(horizontal = MusePaddings.itemGap, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (extra != null) {
            Surface(shape = MuseShapes.pill) { extra() }
        }
        Spacer(Modifier.weight(1f))
        if (pageCount > 1) {
            Surface(shape = MuseShapes.pill) {
                Text(
                    text = "${page + 1} / $pageCount",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = MusePaddings.itemGap, vertical = MuseSpacing.sm),
                )
            }
        }
        ImagePreviewIconButton(icon = MuseIcons.x, label = stringResource(R.string.common_close), onClick = onDismiss)
    }
}

@Composable
private fun ImagePreviewIconButton(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(MuseIconSizes.touchTarget),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = colors.surface,
            contentColor = colors.onSurface,
            disabledContainerColor = colors.surface,
            disabledContentColor = colors.onSurface.copy(alpha = MuseAlpha.disabled),
        ),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(MuseIconSizes.iconMedium))
    }
}
