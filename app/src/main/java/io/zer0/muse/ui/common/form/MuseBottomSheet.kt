@file:Suppress("FunctionNaming", "LongMethod")

package io.zer0.muse.ui.common.form

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseOverlayWindowExit
import io.zer0.muse.ui.common.feedback.rememberMuseModalOpenness
import io.zer0.muse.ui.common.surface.LocalMuseCompactList
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.museModalScrim
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSheetSizes
import io.zer0.muse.ui.theme.glassSurfaceModifier
import kotlinx.coroutines.launch

internal val LocalMuseSheetDismiss = staticCompositionLocalOf<(() -> Unit)?> { null }

private val BottomSheetSurfaceShape = RoundedCornerShape(
    topStart = MuseCornerRadius.SHEET.dp,
    topEnd = MuseCornerRadius.SHEET.dp,
)

/** 计算包含底部导航安全区后的面板最大业务高度。 */
internal fun calculateBottomSheetHeight(
    maxHeight: androidx.compose.ui.unit.Dp,
    fraction: Float,
    bottomInset: androidx.compose.ui.unit.Dp,
): androidx.compose.ui.unit.Dp = ((maxHeight - bottomInset).coerceAtLeast(0.dp) * fraction.coerceIn(0f, 1f)).coerceAtLeast(0.dp)

/** 保留旧 Popup 几何回归测试；当前面板不读取跨窗口坐标。 */
internal fun calculateBottomPopupPosition(windowSize: IntSize, popupContentSize: IntSize, bottomInsetPx: Int, gapPx: Int): IntOffset {
    val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
    val x = ((windowSize.width - popupContentSize.width) / 2).coerceIn(0, maxX)
    val y = (windowSize.height - bottomInsetPx.coerceAtLeast(0) - gapPx.coerceAtLeast(0) - popupContentSize.height).coerceAtLeast(0)
    return IntOffset(x, y)
}

/**
 * F3.2: 拖拽释放后的去向决策（纯函数，便于把边界语义钉成断言）。
 *
 * 规则：位移超过阈值直接关闭；速度足够大且位移过了阈值三成算轻弹（fling）关闭；
 * 其余回弹。把规则抽出来的原因：内联在手势回调里时，任何一条边界改动都
 * 只能靠真机复现才能发现，而这个决策完全可以离线判定。
 */
internal enum class SheetSettleTarget { DISMISS, SETTLE }

internal fun sheetSettleDecision(
    dragPx: Float,
    velocityPxPerSec: Float,
    dismissThresholdPx: Float,
    flingVelocityPxPerSec: Float = 800f,
): SheetSettleTarget = when {
    dragPx >= dismissThresholdPx -> SheetSettleTarget.DISMISS
    velocityPxPerSec >= flingVelocityPxPerSec && dragPx >= dismissThresholdPx * 0.35f -> SheetSettleTarget.DISMISS
    else -> SheetSettleTarget.SETTLE
}

internal fun sheetScrimAlpha(openness: Float, dragPx: Float, heightPx: Float): Float {
    val dragged = if (heightPx > 0f) (dragPx / heightPx).coerceIn(0f, 1f) else 0f
    return openness.coerceIn(0f, 1f) * (1f - dragged)
}

/**
 * 全项目底部面板入口。
 *
 * Dialog 内统一测量安全区和底部位置，避免 Popup 的宿主/弹层坐标系差异。
 * 遮罩单独裁掉导航栏；面板底色铺至屏幕底，内容留出手势区和键盘。
 * Material3 的内置全屏 scrim 无法单独排除导航栏，因此在这里使用受控外壳。
 *
 * 把手拖动和系统返回只更新表面位移，关闭立即交给调用方。
 *
 * @param canDismiss 是否可预览返回。脏表单可关闭预览，同时让关闭请求到达确认流程。
 * @param paneTitle 面板名称，沿用可见标题或打开面板的控件名称。
 * @param canRequestDismiss 当前是否接收关闭请求。
 */
@Composable
fun MuseBottomSheet(
    onDismissRequest: () -> Unit,
    maxHeightFraction: Float = 0.78f,
    horizontalPadding: androidx.compose.ui.unit.Dp = MusePaddings.screen,
    bottomContentSpacing: androidx.compose.ui.unit.Dp = MusePaddings.contentGap,
    canDismiss: () -> Boolean = { true },
    headerContent: (@Composable ColumnScope.() -> Unit)? = null,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    scrollContent: Boolean = true,
    footerContent: (@Composable ColumnScope.() -> Unit)? = null,
    dismissRequested: Boolean = false,
    returnToBottom: Boolean = false,
    paneTitle: String? = null,
    canRequestDismiss: () -> Boolean = { true },
    content: @Composable ColumnScope.() -> Unit,
) {
    val latestOnDismiss by rememberUpdatedState(onDismissRequest)
    if (dismissRequested) {
        // 先移除独立窗口的输入和焦点，调用方可在同一帧确认关闭。
        LaunchedEffect(Unit) { latestOnDismiss() }
        return
    }
    val latestCanRequestDismiss by rememberUpdatedState(canRequestDismiss)
    val scope = rememberCoroutineScope()
    val requestDismiss = remember {
        var dispatched = false
        val request: () -> Boolean = {
            if (!dispatched && latestCanRequestDismiss()) {
                dispatched = true
                // 宿主可能拒绝关闭或弹出确认。合并同帧的返回、遮罩及无障碍请求。
                scope.launch { withFrameNanos { dispatched = false } }
                latestOnDismiss()
                true
            } else {
                false
            }
        }
        request
    }
    Dialog(
        onDismissRequest = { requestDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = securePolicy,
        ),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        MuseOverlayWindowExit(animate = securePolicy != SecureFlagPolicy.SecureOn, sheet = true)
        val reduced = MuseMotion.isReducedMotion()
        val openness by rememberMuseModalOpenness(
            enterDuration = MuseAnimation.NAV_VERTICAL_ENTER_MS,
            backEnabled = true,
            onBack = { requestDismiss() },
            canPreviewBack = { latestCanRequestDismiss() && canDismiss() },
        )
        val dismissLabel = if (paneTitle.isNullOrBlank()) null else stringResource(R.string.muse_bottom_sheet_dismiss)
        val dismissalSemantics = Modifier.semantics {
            if (dismissLabel != null && latestCanRequestDismiss()) {
                contentDescription = dismissLabel
                role = Role.Button
                onClick(label = dismissLabel, action = requestDismiss)
                dismiss(label = dismissLabel, action = requestDismiss)
            }
        }
        val sheetHeight = remember { mutableFloatStateOf(0f) }
        val dragOffset = remember { mutableFloatStateOf(0f) }
        val density = LocalDensity.current
        val bottomInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        alpha = if (reduced) 1f else sheetScrimAlpha(openness, dragOffset.floatValue, sheetHeight.floatValue)
                    }
                    .museModalScrim()
                    .pointerInput(requestDismiss) { detectTapGestures { requestDismiss() } }
                    .testTag("muse-sheet-scrim")
                    .semantics { hideFromAccessibility() },
            )
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
                val sheetMaxHeight = calculateBottomSheetHeight(maxHeight, maxHeightFraction, bottomInset) + bottomInset
                val travelFraction = if (returnToBottom) MuseAnimation.SLIDE_FRACTION_NAV_PAGE else MuseAnimation.SLIDE_FRACTION_NAV_UNDER
                val glassConfig = LocalLiquidGlass.current
                val sheetGlassMod = if (glassConfig.enabled) {
                    glassSurfaceModifier(
                        shape = BottomSheetSurfaceShape,
                        surfaceColor = MaterialTheme.colorScheme.surface,
                        config = glassConfig,
                        backdrop = null,
                        role = GlassRole.COMPOSER,
                    )
                } else {
                    Modifier
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = sheetMaxHeight)
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { sheetHeight.floatValue = it.height.toFloat() }
                        .semantics {
                            if (!paneTitle.isNullOrBlank()) {
                                this.paneTitle = paneTitle
                            }
                        }
                        .graphicsLayer {
                            if (!reduced) {
                                translationY = (1f - openness) * size.height * travelFraction +
                                    dragOffset.floatValue.coerceAtMost(size.height)
                            }
                        }
                        .then(sheetGlassMod),
                    shape = BottomSheetSurfaceShape,
                    color = if (glassConfig.enabled) Color.Transparent else MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = MuseElevation.none,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier.testTag("muse-sheet-handle")
                                .then(dismissalSemantics)
                                .museBottomSheetDrag(dragOffset, onDismiss = { requestDismiss() }),
                        ) { SheetHandle() }
                        CompositionLocalProvider(
                            LocalMuseCompactList provides true,
                            LocalMuseSheetDismiss provides { requestDismiss() },
                        ) {
                            if (headerContent != null) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .padding(horizontal = horizontalPadding),
                                ) {
                                    headerContent()
                                }
                            }
                            val bodyScroll = if (scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier
                            val bodyInsets = if (footerContent == null) Modifier.navigationBarsPadding() else Modifier
                            Column(
                                Modifier.fillMaxWidth().weight(1f, fill = false)
                                    .then(bodyInsets)
                                    .then(bodyScroll)
                                    .padding(horizontal = horizontalPadding, vertical = MusePaddings.contentGap),
                            ) {
                                content()
                                if (bottomContentSpacing > 0.dp) Spacer(Modifier.height(bottomContentSpacing))
                            }
                            if (footerContent != null) {
                                Column(
                                    Modifier.fillMaxWidth().navigationBarsPadding()
                                        .padding(horizontal = horizontalPadding, vertical = MusePaddings.contentGap),
                                    content = footerContent,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 顶部把手保留交互带，支持向下滑动关闭。 */
@Composable
fun SheetHandle() {
    Box(
        modifier = Modifier.fillMaxWidth().height(MuseSheetSizes.handleBandHeight),
        contentAlignment = Alignment.Center,
    ) {
        Spacer(
            Modifier.width(MuseSheetSizes.handleWidth).height(MuseSheetSizes.handleHeight)
                .clip(RoundedCornerShape(MuseSheetSizes.handleCornerRadius))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
    }
}
