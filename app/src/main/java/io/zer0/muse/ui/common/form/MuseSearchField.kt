@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.common.form

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

/**
 * 可输入的胶囊搜索框：放大镜 + 输入区 + 非空时的清除按钮。
 *
 * 与只负责「点击进入搜索态」的 [MuseSearchBar] 不同，这里是真正的输入控件，
 * 供设置页内的列表过滤（供应商预设、工具、日志、教程等）共用，避免各页各写一套 BasicTextField。
 */
@Composable
fun MuseSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    minHeight: Dp = MuseIconSizes.touchTarget,
    searchActionLabel: String? = null,
    clearActionLabel: String = stringResource(R.string.audit_log_clear_search),
) {
    val focusManager = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyMedium
    var focused by remember { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.pill,
        color = containerColor,
        contentColor = colors.onSurface,
        border = when {
            focused -> BorderStroke(MuseBorderWidth.thin, colors.inputOutline(true))
            containerColor.alpha == 0f -> null
            else -> BorderStroke(MuseBorderWidth.hairline, colors.inputOutline(false))
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = placeholder },
            singleLine = true,
            textStyle = textStyle.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch?.invoke() ?: focusManager.clearFocus() }),
            decorationBox = { innerTextField ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeight)
                        .padding(start = MuseSpacing.md, end = MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (searchActionLabel == null || onSearch == null) {
                        SearchFieldIcon(focused)
                    } else {
                        MuseTactileButton(
                            icon = MuseIcons.search,
                            onClick = onSearch,
                            contentDescription = searchActionLabel,
                        )
                    }
                    Box(Modifier.weight(1f).padding(vertical = MuseSpacing.xs), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = textStyle,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                    if (query.isNotEmpty()) {
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            onClick = { onQueryChange("") },
                            iconSize = MuseIconSizes.iconSmall,
                            contentDescription = clearActionLabel,
                            tint = colors.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun SearchFieldIcon(focused: Boolean) {
    val colors = MaterialTheme.colorScheme
    val target = if (focused) colors.primary else colors.onSurfaceVariant
    val tint = if (MuseMotion.isReducedMotion()) {
        target
    } else {
        animateColorAsState(
            targetValue = target,
            animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
            label = "search focus",
        ).value
    }
    Icon(
        imageVector = MuseIcons.search,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(MuseIconSizes.iconMedium),
    )
}
