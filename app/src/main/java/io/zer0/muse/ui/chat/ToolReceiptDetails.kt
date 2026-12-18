package io.zer0.muse.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.markdown.rememberWebLinkAction
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodySmallMedium
import io.zer0.muse.web.SearchReceiptItem

@Composable
internal fun ToolReceiptDisclosure(title: String, identity: String, content: @Composable () -> Unit) {
    var open by rememberSaveable(identity) { mutableStateOf(false) }
    val stateLabel = stringResource(if (open) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed)
    val actionLabel = stringResource(if (open) R.string.action_collapse else R.string.common_expand)
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = actionLabel) { open = !open }
            .semantics { stateDescription = stateLabel }
            .padding(vertical = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(MuseIcons.chevronDown, null,
            modifier = Modifier.size(MuseIconSizes.iconSmall).rotate(if (open) 180f else 0f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) content()
}

@Composable
internal fun SearchReceiptList(items: List<SearchReceiptItem>, identity: String) {
    val openLink = rememberWebLinkAction(identity)
    var all by rememberSaveable(identity) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    for (entry in if (all) items else items.take(3)) {
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
        Column(
            modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { openLink(entry.url, false) }
                .padding(vertical = MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(entry.domain, color = colors.primary, style = typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(entry.title, color = colors.onSurface, style = typography.bodySmallMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.snippet.isNotBlank()) {
                Text(entry.snippet, color = colors.onSurfaceVariant, style = typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (items.size > 3) {
        val toggleLabel = if (all) stringResource(R.string.action_collapse) else stringResource(R.string.tool_receipt_more, items.size - 3)
        val toggleState = stringResource(if (all) R.string.ux91_traceui_expanded else R.string.ux91_traceui_collapsed)
        Text(
            toggleLabel,
            modifier = Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = toggleLabel) { all = !all }
                .semantics { stateDescription = toggleState }
                .padding(vertical = MuseSpacing.sm),
            style = typography.labelMedium, color = colors.primary,
        )
    }
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
}
