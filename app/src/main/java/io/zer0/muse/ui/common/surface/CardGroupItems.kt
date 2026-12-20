@file:Suppress("FunctionNaming", "LongParameterList")

package io.zer0.muse.ui.common.surface

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.mediumEmphasis

/**
 * [CardGroupScope] 的标准行 DSL。
 *
 * 设置页的行形态只有几种：左标题右开关、导航行、居中动作行、居中破坏性行、滑块行。
 * 把它们固化成扩展函数，页面里就不再各自手写 Row / padding / 字号，
 * 行高、字号、分隔线全部由 [CardGroup] + [MuseListItem] 统一承担。
 */

/** 左标题 + 右开关。整行可点，点击等同切换开关。 */
fun CardGroupScope.switchItem(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    key: Any? = null,
    subtitle: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    titleMaxLines: Int = TITLE_MAX_LINES,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    content(key = key, hasLeading = icon != null || leadingContent != null) {
        SettingsSwitchRow(
            icon = icon,
            title = title,
            subtitle = subtitle,
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = modifier,
            titleMaxLines = titleMaxLines,
            leadingContent = leadingContent,
        )
    }
}

/** 导航行：标题（可带副标题与当前值）+ 右侧箭头。 */
fun CardGroupScope.navigationItem(
    title: String,
    onClick: () -> Unit,
    key: Any? = null,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    titleMaxLines: Int = TITLE_MAX_LINES,
    wrapValue: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    item(
        key = key,
        onClick = if (enabled) onClick else null,
        modifier = modifier.then(
            if (enabled) Modifier else Modifier.alpha(MuseAlpha.disabled),
        ),
        leadingContent = leadingContent ?: icon?.let { { MuseSettingsIcon(it) } },
        supportingContent = subtitle?.let { summary ->
            {
                if (wrapValue) {
                    Text(summary, modifier = Modifier.fillMaxWidth())
                } else {
                    Text(summary, maxLines = SUBTITLE_MAX_LINES, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        trailingContent = {
            val expansionLabel = expanded?.let {
                stringResource(if (it) R.string.common_collapse else R.string.common_expand)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics { expansionLabel?.let { stateDescription = it } },
            ) {
                if (value != null && !wrapValue) {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.layout { measurable, constraints ->
                            val cap = if (constraints.hasBoundedWidth) {
                                (constraints.maxWidth * MuseSettingsSizes.summaryMaxWidthFraction).toInt()
                            } else {
                                constraints.maxWidth
                            }
                            val text = measurable.measure(constraints.copy(minWidth = 0, maxWidth = cap))
                            layout(text.width, text.height) { text.placeRelative(0, 0) }
                        }.padding(end = MuseSpacing.xs),
                    )
                }
                if (expanded == null) {
                    ChevronRight()
                } else {
                    val angle = if (expanded) 180f else 0f
                    val rotation = if (MuseMotion.isReducedMotion()) null else animateFloatAsState(
                        targetValue = angle,
                        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
                        label = "settingsExpansion",
                    )
                    Icon(
                        imageVector = MuseIcons.chevronDown,
                        contentDescription = null,
                        modifier = Modifier.size(MuseIconSizes.iconTiny).graphicsLayer {
                            rotationZ = rotation?.value ?: angle
                        },
                    )
                }
            }
        },
        headlineContent = {
            if (wrapValue && value != null) {
                FlexibleNavigationValue(title, value)
            } else {
                Text(text = title, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
            }
        },
    )
}

@Composable
private fun FlexibleNavigationValue(title: String, value: String) {
    val measurer = rememberTextMeasurer()
    val titleStyle = LocalTextStyle.current
    val valueStyle = MaterialTheme.typography.bodySmall
    val gap = with(LocalDensity.current) { MuseSpacing.sm.roundToPx() }
    val valueWidth = measurer.measure(value, valueStyle, softWrap = false).size.width + 1
    val width = measurer.measure(title, titleStyle, softWrap = false).size.width + gap + valueWidth
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (width > constraints.maxWidth || '\n' in title || '\n' in value) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(title, modifier = Modifier.fillMaxWidth())
                Text(value, modifier = Modifier.fillMaxWidth(), style = valueStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f), maxLines = 1)
                Spacer(Modifier.width(MuseSpacing.sm))
                Text(
                    value,
                    modifier = Modifier.width(with(LocalDensity.current) { valueWidth.toDp() }),
                    maxLines = 1,
                    style = valueStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 居中主色动作行（测试连接、刷新、导入等）。[loading] 时在文字前显示转圈并忽略点击。 */
fun CardGroupScope.actionItem(
    title: String,
    onClick: () -> Unit,
    key: Any? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    titleMaxLines: Int = TITLE_MAX_LINES,
) {
    item(
        key = key,
        modifier = modifier,
        onClick = if (enabled && !loading) onClick else null,
        leadingContent = icon?.let { { MuseSettingsIcon(it) } },
        headlineContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (loading) {
                    MuseSpinner(size = MuseIconSizes.iconSmall)
                    Spacer(Modifier.width(MuseSpacing.sm))
                }
                Text(
                    text = title,
                    style = LocalTextStyle.current.mediumEmphasis,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = MuseAlpha.disabled)
                    },
                    textAlign = TextAlign.Center,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    )
}

/** 居中错误色破坏性行。应单独放在页面最底部的独立 [CardGroup] 里，并配确认弹窗。 */
fun CardGroupScope.destructiveItem(title: String, onClick: () -> Unit, key: Any? = null, enabled: Boolean = true) {
    item(
        key = key,
        onClick = if (enabled) onClick else null,
        headlineContent = {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
                    .alpha(if (enabled) 1f else MuseAlpha.disabled)
                    .padding(MuseSpacing.sm),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** 滑块行：首行左标题右数值，下方通栏滑块。 */
fun CardGroupScope.sliderItem(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    key: Any? = null,
    steps: Int = 0,
    subtitle: String? = null,
    onValueChangeFinished: () -> Unit = {},
) {
    content(key = key) {
        SettingsSliderRow(
            title = title,
            subtitle = subtitle,
            value = value,
            valueRange = valueRange,
            steps = steps,
            valueText = valueText,
            onValueChange = onValueChange,
            onValueInput = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

private const val TITLE_MAX_LINES = 1
private const val SUBTITLE_MAX_LINES = 2
