package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.pill

@Composable
internal fun Ui106LibraryAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    emphasis: Boolean = false,
    trailingIcon: ImageVector? = null,
    detail: String? = null,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = if (emphasis) MuseShapes.pill else MuseShapes.medium,
        color = if (emphasis) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (emphasis) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        border = if (emphasis) null else BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val alpha = if (enabled) 1f else MuseAlpha.disabledContent
            val ink = (if (emphasis) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface).copy(alpha = alpha)
            val subdued = (if (emphasis) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = alpha)
            Icon(icon, contentDescription = null, tint = subdued, modifier = Modifier.size(MuseIconSizes.iconMedium))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = ink,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                detail?.let {
                    Text(
                        it,
                        color = subdued,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailingIcon?.let { Icon(it, contentDescription = null, tint = subdued, modifier = Modifier.size(MuseIconSizes.iconSmall)) }
        }
    }
}

@Composable
internal fun Ui106LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    requestFocus: Boolean,
    onFocused: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val label = stringResource(R.string.knowledge_search_placeholder)
    MuseSearchField(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = label,
        modifier = Modifier.focusRequester(focusRequester)
            .testTag("ui106_library_search_field"),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        minHeight = MuseIconSizes.touchTarget,
    )
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            focusRequester.requestFocus()
            keyboard?.show()
            onFocused()
        }
    }
}

@Composable
internal fun Ui106LibraryLayoutSelector(shelf: Boolean, onChange: (Boolean) -> Unit) {
    Surface(
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.selectableGroup()) {
            Ui106LibraryLayoutOption(
                label = stringResource(R.string.ui106_library_shelf),
                icon = MuseIcons.layoutColumns,
                selected = shelf,
                onClick = { onChange(true) },
            )
            Ui106LibraryLayoutOption(
                label = stringResource(R.string.ui106_library_list),
                icon = MuseIcons.menu,
                selected = !shelf,
                onClick = { onChange(false) },
            )
        }
    }
}

@Composable
private fun Ui106LibraryLayoutOption(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        shape = MuseShapes.pill,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(
            Modifier.size(MuseIconSizes.touchTarget),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.accentColors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
    }
}

internal data class Ui106LibraryOption(val label: String, val selected: Boolean, val onSelect: () -> Unit)

@Composable
internal fun Ui106LibraryChoiceDialog(title: String, options: List<Ui106LibraryOption>, onDismiss: () -> Unit) {
    MuseDialog(
        title = title,
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_cancel),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                options.forEach { option ->
                    MuseChoiceRow(
                        title = option.label,
                        modifier = Modifier.fillMaxWidth(),
                        selected = option.selected,
                        onClick = {
                            onDismiss()
                            option.onSelect()
                        },
                    )
                }
            }
        },
    )
}
