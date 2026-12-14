package io.zer0.muse.ui.common.surface

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import io.zer0.muse.ui.theme.LocalInsideBackdropRecorder
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop

/**
 * 普通页面统一骨架。
 *
 * topBar 默认认为调用方已经通过 [MuseTopBar] 处理状态栏；自定义顶栏可传
 * [topBarHandlesInsets] = false，由骨架代为处理。这样“谁负责 status bar”只有一处。
 *
 * 当液态玻璃开启且调用方未显式传入 [contentBackdrop] 时，自动在页面正文区建立一层
 * backdrop 记录器，并向 topBar / bottomBar / FAB / snackbar 提供实时采样源。
 */
@Composable
fun MusePageScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    containerColor: Color = MaterialTheme.colorScheme.background,
    topBarHandlesInsets: Boolean = true,
    contentBackdrop: LayerBackdrop? = null,
    enableAutoBackdrop: Boolean = true,
    chromeBackdrop: Backdrop? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val glassConfig = LocalLiquidGlass.current
    val autoBackdrop = if (enableAutoBackdrop && contentBackdrop == null && !LocalInsideBackdropRecorder.current) {
        rememberGlassBackdrop(
            glassConfig,
        )
    } else {
        null
    }
    val effectiveBackdrop = contentBackdrop ?: autoBackdrop
    val resolvedChromeBackdrop = chromeBackdrop ?: effectiveBackdrop ?: LocalLayerBackdrop.current

    Scaffold(
        modifier = modifier,
        topBar = {
            CompositionLocalProvider(LocalLayerBackdrop provides resolvedChromeBackdrop) {
                if (topBarHandlesInsets) {
                    topBar()
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (glassConfig.enabled) Color.Transparent else containerColor)
                            .museTopBarInsets(),
                    ) { topBar() }
                }
            }
        },
        bottomBar = {
            CompositionLocalProvider(LocalLayerBackdrop provides resolvedChromeBackdrop) {
                bottomBar()
            }
        },
        snackbarHost = {
            CompositionLocalProvider(LocalLayerBackdrop provides resolvedChromeBackdrop) {
                snackbarHost()
            }
        },
        floatingActionButton = {
            CompositionLocalProvider(LocalLayerBackdrop provides resolvedChromeBackdrop) {
                floatingActionButton()
            }
        },
        containerColor = containerColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        if (effectiveBackdrop == null) {
            content(innerPadding)
        } else {
            Box(Modifier.fillMaxSize().recordGlassBackdrop(effectiveBackdrop)) {
                CompositionLocalProvider(
                    LocalLayerBackdrop provides null,
                    LocalInsideBackdropRecorder provides true,
                ) { content(innerPadding) }
            }
        }
    }
}
