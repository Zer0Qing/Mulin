package io.zer0.muse.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleSmallStrong

@Composable
internal fun Ui106FindHeading(title: String, count: Int? = null) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(top = MuseSpacing.lg, bottom = MuseSpacing.xs)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmallStrong,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                text = stringResource(R.string.ui106_find_result_count, count),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun Ui106FindDivider() {
    HorizontalDivider(thickness = MuseBorderWidth.hairline, color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun Ui106FindRow(
    title: AnnotatedString,
    icon: ImageVector,
    onClick: () -> Unit,
    preview: AnnotatedString? = null,
    metadata: String? = null,
    enabled: Boolean = true,
    selected: Boolean? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f)
                    .then(
                        if (selected == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                        else Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox) { onClick() },
                    )
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .padding(vertical = MuseSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(icon, null, Modifier.size(MuseIconSizes.iconMedium), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmallStrong,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (preview != null && preview.isNotBlank()) {
                        Text(
                            text = preview,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!metadata.isNullOrBlank()) {
                        Text(
                            text = metadata,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (selected != null) {
                    MuseCheckbox(checked = selected, onCheckedChange = null)
                } else if (actions == null) {
                    Icon(
                        MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconSmall),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            actions?.invoke()
        }
        Ui106FindDivider()
    }
}

internal data class Ui106FindAction(val label: String, val onClick: () -> Unit, val destructive: Boolean = false)

@Composable
internal fun Ui106FindMenu(
    title: String,
    actions: List<Ui106FindAction>,
    enabled: Boolean = true,
) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            contentDescription = stringResource(R.string.chat_list_item_more_actions, title),
            enabled = enabled,
            size = MuseIconSizes.touchTarget,
            onClick = open,
        )
        MuseDropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
            for (action in actions) {
                MuseDropdownOption(
                    text = {
                        Text(
                            text = action.label,
                            color = if (action.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        expanded = false
                        action.onClick()
                    },
                )
            }
        }
    }
}

internal fun ui106FindMatches(query: String, vararg fields: String?): Boolean {
    val keyword = query.trim()
    return keyword.isEmpty() || fields.any { it?.contains(keyword, ignoreCase = true) == true }
}

internal fun ui106FindMetadata(vararg fields: String?): String =
    fields.filterNotNull().filter(String::isNotBlank).joinToString(" · ")

@Composable
internal fun Ui106SearchFilters(selection: Int, showAll: Boolean, showGroups: Boolean, enabled: Boolean, onSelect: (Int) -> Unit) {
    val filters = if (showAll) {
        buildList {
            add(0 to R.string.search_tab_all)
            add(3 to R.string.search_tab_sessions)
            add(1 to R.string.search_section_messages)
            if (showGroups) add(4 to R.string.groupchat_list_title)
            add(2 to R.string.search_tab_library)
        }
    } else {
        listOf(0 to R.string.search_tab_sessions, 1 to R.string.search_section_messages, 2 to R.string.search_tab_library)
    }
    MusePageTabs(
        tabs = filters.map { (_, label) -> stringResource(label) },
        selectedIndex = filters.indexOfFirst { (id, _) -> id == selection },
        onSelect = { onSelect(filters[it].first) },
        enabled = enabled,
        modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
    )
}
