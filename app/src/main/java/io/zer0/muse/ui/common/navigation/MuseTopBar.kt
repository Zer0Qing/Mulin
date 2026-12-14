package io.zer0.muse.ui.common.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.museTopBarInsets
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings

/**
 * 通用顶部栏 — 替代 Material TopAppBar / LargeTopAppBar。
 *
 * 结构:statusBarsPadding → 返回按钮行 → Large Title(可选)。
 * 适用于所有子页面(设置子页/助手/知识库/记忆/翻译等)。
 *
 * @param title 标题文本
 * @param onBack 返回回调(为 null 时不显示返回按钮)
 * @param largeTitle 是否使用 Large Title 样式(32dp 粗体)
 * @param actions 右侧操作区(如按钮/图标)
 * @param modifier 修饰符
 */
@Composable
fun MuseTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = false,
    actions: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    titleModifier: Modifier = Modifier,
    backEnabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .museTopBarInsets(),
    ) {
        // 返回按钮 + 标题同行(普通模式)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.chipInnerTight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Box(contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier.size(MuseFloatingIslandSizes.circleSize),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                        shadowElevation = MuseElevation.high,
                    ) {}
                    MuseTactileButton(
                        icon = MuseIcons.arrowLeft,
                        contentDescription = stringResource(R.string.action_back),
                        tint = MaterialTheme.colorScheme.onSurface,
                        iconSize = MuseIconSizes.iconMedium,
                        onClick = onBack,
                        enabled = backEnabled,
                    )
                }
            }
            if (!largeTitle) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(MusePaddings.bubbleInner)
                        .then(titleModifier),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            actions()
        }
        // Large Title 独占一行(字号走 displayLarge 令牌)
        if (largeTitle) {
            Text(
                text = title,
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(horizontal = MusePaddings.messageGap, vertical = MusePaddings.tightGap),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MuseBorderWidth.hairline)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}
