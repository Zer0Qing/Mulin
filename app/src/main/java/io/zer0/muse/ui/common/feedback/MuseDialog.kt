@file:Suppress("FunctionNaming", "LongParameterList", "LongMethod")

package io.zer0.muse.ui.common.feedback

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.zer0.muse.R
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.museModalScrim
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseCapsuleButtonSizes
import io.zer0.muse.ui.theme.MuseDialogSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill

internal const val MUSE_DIALOG_SCRIM_TAG = "muse-dialog-scrim"
internal const val MUSE_DIALOG_CARD_TAG = "muse-dialog-card"

/**
 * 紧凑确认/短表单弹窗。系统栏与键盘避让属于外壳，不计入卡片高度。
 *
 * 卡片略低于中心，短操作并排；放大字号回退纵排。按钮视觉 40dp、触摸区域至少 48dp。
 * 长表单或浏览列表走 MuseBottomSheet / MuseSelectionSheet。
 */
@Composable
fun MuseDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    content: @Composable () -> Unit,
    confirmText: String = stringResource(R.string.common_confirm),
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    dismissText: String? = stringResource(R.string.common_cancel),
    onDismiss: (() -> Unit)? = null,
    destructive: Boolean = false,
    properties: DialogProperties = DialogProperties(
        dismissOnClickOutside = true,
        dismissOnBackPress = true,
        decorFitsSystemWindows = false,
        usePlatformDefaultWidth = false,
    ),
    scrollContent: Boolean = true,
    confirmModifier: Modifier = Modifier,
    dismissModifier: Modifier = Modifier,
) {
    val stackActions = LocalDensity.current.fontScale > 1.3f
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        MuseDialogWindowEffect(forceFullScreen = true)
        MuseOverlayWindowExit(animate = !destructive && properties.securePolicy != SecureFlagPolicy.SecureOn)
        val openness by rememberMuseModalOpenness(
            enterDuration = MuseAnimation.FAST_NORMAL_MS,
            backEnabled = properties.dismissOnBackPress,
            onBack = onDismissRequest,
            animate = !destructive,
        )
        val reduced = MuseMotion.isReducedMotion() || destructive
        Box(modifier = Modifier.fillMaxSize()) {
            // Keep the dismiss action separate from the card's title and form fields.
            Box(
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (reduced) 1f else openness }.museModalScrim()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = properties.dismissOnClickOutside,
                        onClick = onDismissRequest,
                    ).testTag(MUSE_DIALOG_SCRIM_TAG),
            )
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding()
                    .padding(horizontal = MuseDialogSizes.edgePadding),
                contentAlignment = BiasAlignment(0f, 0.1f),
            ) {
                // 内容区高度按可视高度的 78% 与固定上限取小：字段较多的弹窗
                // 只给半屏会让下半部分字段完全不可见（不是滚动到底就完事）。
                val contentHeight = minOf(MuseDialogSizes.contentMaxHeight, maxHeight * 0.78f)
                Surface(
                    shape = MuseShapes.largeCard,
                    color = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = MuseElevation.none,
                    shadowElevation = MuseElevation.modal,
                    border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.widthIn(max = MuseDialogSizes.maxWidth)
                        .heightIn(max = maxHeight)
                        .testTag(MUSE_DIALOG_CARD_TAG)
                        .graphicsLayer { alpha = if (reduced) 1f else 0.5f + openness * 0.5f },
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = MuseDialogSizes.contentPadding,
                            vertical = MuseSpacing.lg,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (title != null) {
                            Text(
                                text = title,
                                modifier = Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(MusePaddings.auxGap))
                        }
                        Box(
                            // 固定标题和操作先测量，正文仅占剩余空间，避免键盘/横屏时把按钮挤出卡片。
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                                .heightIn(max = contentHeight)
                                .then(if (scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) { Column(horizontalAlignment = Alignment.CenterHorizontally) { content() } }
                        if (onConfirm != null || dismissText != null) {
                            Spacer(Modifier.height(MusePaddings.auxGap))
                            val actions: @Composable (Modifier) -> Unit = { buttonModifier ->
                                if (dismissText != null) {
                                    MuseDialogButton(
                                        text = dismissText,
                                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = buttonModifier.then(dismissModifier),
                                        onClick = { onDismiss?.invoke() ?: onDismissRequest() },
                                    )
                                }
                                if (onConfirm != null) {
                                    MuseDialogButton(
                                        text = confirmText,
                                        backgroundColor = if (destructive) MaterialTheme.colorScheme.surfaceContainer else MuseActionColors.container,
                                        contentColor = if (destructive) MaterialTheme.colorScheme.error else MuseActionColors.content,
                                        enabled = confirmEnabled,
                                        modifier = buttonModifier.then(confirmModifier),
                                        onClick = onConfirm,
                                    )
                                }
                            }
                            if (stackActions) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                                ) { actions(Modifier.fillMaxWidth()) }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                                ) { actions(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 胶囊视觉与触摸尺寸分离，长文字可以增高，不做缩字或裁切。 */
@Composable
private fun MuseDialogButton(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    val reduced = MuseMotion.isReducedMotion()
    val fill = when {
        !enabled -> backgroundColor.copy(alpha = MuseAlpha.disabled)
        focused || (reduced && isPressed) -> contentColor.copy(alpha = MuseAlpha.pressedOverlay).compositeOver(backgroundColor)
        else -> backgroundColor
    }
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled && !reduced) MuseCapsuleButtonSizes.pressScale else 1f,
        animationSpec = MuseMotion.spring(MuseSpringTier.RESPONSIVE),
        label = "dialogBtnScale",
    )
    Box(
        modifier = modifier.heightIn(min = MuseIconSizes.touchTarget).clickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            enabled = enabled,
            onClick = onClick,
        ).graphicsLayer {
            scaleX = scale
            scaleY = scale
        },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = MuseDialogSizes.buttonVisualHeight)
                .background(fill, MuseShapes.pill)
                .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.contentGap),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLargeStrong,
                color = contentColor,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 仅标题、消息和一个确认操作的提示弹窗。 */
@Composable
fun MuseAlertDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    message: String,
    confirmText: String = stringResource(R.string.common_got_it),
    onConfirm: () -> Unit = {},
) {
    MuseDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        content = {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        },
        confirmText = confirmText,
        onConfirm = {
            onConfirm()
            onDismissRequest()
        },
        dismissText = null,
    )
}
