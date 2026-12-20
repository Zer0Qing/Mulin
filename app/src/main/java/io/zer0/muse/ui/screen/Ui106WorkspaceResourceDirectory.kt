package io.zer0.muse.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.muse.R
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.ui.chat.ToolCallVisuals
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.statusColors

internal enum class Ui106ToolsGroup(@StringRes val label: Int) {
    ALL(R.string.common_all),
    MATERIALS(R.string.ui106_workspace_materials),
    CREATE(R.string.ui106_workspace_creation),
    EXTENSIONS(R.string.ui106_workspace_extensions),
}

internal data class Ui106ResourceLink(
    val id: String,
    val title: String,
    val icon: ImageVector,
    val group: Ui106ToolsGroup,
    val open: () -> Unit,
)

@Composable
internal fun ui106ResourceLinks(
    onOpenInbox: () -> Unit,
    onOpenQuickTask: () -> Unit,
    onOpenMediaStudio: (() -> Unit)?,
    onOpenArtifactCenter: (() -> Unit)?,
    onOpenApprovals: (() -> Unit)?,
    onOpenKnowledge: (() -> Unit)? = null,
    onOpenAssistants: (() -> Unit)? = null,
): List<Ui106ResourceLink> {
    val inbox = stringResource(R.string.quick_task_inbox_title)
    val quickTask = stringResource(R.string.quick_task_title)
    val media = stringResource(R.string.media_studio_title)
    val artifacts = stringResource(R.string.artifact_center_title)
    val approvals = stringResource(R.string.settings_nav_approval)
    val knowledge = stringResource(R.string.knowledge_title)
    val assistants = stringResource(R.string.settings_assistant_manage)
    return listOfNotNull(
        Ui106ResourceLink("inbox", inbox, MuseIcons.inbox, Ui106ToolsGroup.MATERIALS, onOpenInbox),
        onOpenKnowledge?.let {
            Ui106ResourceLink("knowledge", knowledge, MuseIcons.book, Ui106ToolsGroup.MATERIALS, it)
        },
        onOpenArtifactCenter?.let {
            Ui106ResourceLink("artifacts", artifacts, MuseIcons.fileText, Ui106ToolsGroup.MATERIALS, it)
        },
        onOpenMediaStudio?.let {
            Ui106ResourceLink("studio", media, MuseIcons.wand, Ui106ToolsGroup.CREATE, it)
        },
        Ui106ResourceLink("quick_task", quickTask, MuseIcons.bolt, Ui106ToolsGroup.EXTENSIONS, onOpenQuickTask),
        onOpenApprovals?.let {
            Ui106ResourceLink("approvals", approvals, MuseIcons.shield, Ui106ToolsGroup.EXTENSIONS, it)
        },
        onOpenAssistants?.let {
            Ui106ResourceLink("assistants", assistants, MuseIcons.user, Ui106ToolsGroup.EXTENSIONS, it)
        },
    )
}

internal fun List<Ui106ResourceLink>.directoryGroups(
    filter: Ui106ToolsGroup,
    query: String,
    pinnedIds: List<String>,
    recentIds: List<String>,
): Map<Int, List<Ui106ResourceLink>> = buildMap {
    if (filter == Ui106ToolsGroup.ALL && query.isBlank()) {
        val byId = this@directoryGroups.associateBy(Ui106ResourceLink::id)
        val pinned = pinnedIds.mapNotNull(byId::get)
        val recent = recentIds.filterNot { it in pinnedIds }.mapNotNull(byId::get).take(2)
        if (pinned.isNotEmpty()) put(R.string.ui106_workspace_pinned, pinned)
        if (recent.isNotEmpty()) put(R.string.ui106_workspace_recent_tools, recent)
    }

    val featuredIds = values.flatten().mapTo(mutableSetOf(), Ui106ResourceLink::id)
    this@directoryGroups.filter {
        it.id !in featuredIds && (filter == Ui106ToolsGroup.ALL || it.group == filter) &&
            ui106ResourceMatches(query, it.title)
    }.groupBy { it.group.label }.forEach { (title, links) -> put(title, links) }
}

@Composable
internal fun ResourceDirectoryHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMediumStrong,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .padding(start = MuseSpacing.xs, top = MuseSpacing.md, bottom = MuseSpacing.xs)
            .semantics { heading() },
    )
}

@Composable
internal fun ResourceDirectoryRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    endIcon: ImageVector = MuseIcons.chevronRight,
) {
    MuseListItem(
        modifier = modifier,
        onClick = onClick,
        minHeight = MuseIconSizes.touchTarget,
        settingsRow = true,
        contentHorizontalPadding = MuseSettingsSizes.dividerIndentNoIcon,
        leadingContent = { ResourceDirectoryIcon(icon) },
        headlineContent = { Text(title) },
        trailingContent = { ResourceDirectoryIcon(endIcon, size = MuseIconSizes.iconSmall) },
    )
}

@Composable
internal fun ResourceLinkRow(
    link: Ui106ResourceLink,
    pinned: Boolean,
    onPin: () -> Unit,
    onOpen: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ResourceDirectoryRow(
            title = link.title,
            icon = link.icon,
            onClick = onOpen,
            modifier = Modifier.weight(1f),
        )
        MuseTactileButton(
            icon = if (pinned) MuseIcons.check else MuseIcons.pin,
            iconSize = MuseIconSizes.iconSmall,
            contentDescription = stringResource(
                if (pinned) R.string.ui106_workspace_unpin else R.string.ui106_workspace_pin,
                link.title,
            ),
            modifier = Modifier.semantics { selected = pinned },
            tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onPin,
        )
    }
}

@Composable
private fun ResourceDirectoryIcon(image: ImageVector, size: Dp = MuseIconSizes.iconMedium) {
    Icon(
        imageVector = image,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(size),
    )
}

internal fun ui106ResourceMatches(query: String, vararg fields: String): Boolean =
    query.split(ui106ResourceSpace).filter(String::isNotBlank).all { term ->
        fields.any { it.contains(term, ignoreCase = true) }
    }

private val ui106ResourceSpace = Regex("""\s+""")

@Composable
internal fun Ui106CatalogToolRow(entry: ToolCatalogEntry, onClick: () -> Unit) {
    MuseListItem(
        onClick = onClick,
        minHeight = MuseIconSizes.touchTarget,
        settingsRow = true,
        contentHorizontalPadding = MuseSettingsSizes.dividerIndentNoIcon,
        leadingContent = { ResourceDirectoryIcon(ToolCallVisuals.iconFor(entry.tool.name)) },
        headlineContent = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    entry.title,
                    modifier = Modifier.weight(1f, fill = false),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                entry.source?.let {
                    Text(
                        it,
                        modifier = Modifier.weight(0.6f, fill = false),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        trailingContent = {
            if (entry.tool.riskLevel == ToolRiskLevel.HIGH) {
                Ui106ToolRiskBadge(entry.tool.riskLevel)
            } else {
                ResourceDirectoryIcon(MuseIcons.chevronRight, size = MuseIconSizes.iconSmall)
            }
        },
    )
}

@Composable
internal fun Ui106ToolRiskBadge(level: ToolRiskLevel) {
    val statusColors = MaterialTheme.statusColors
    val (label, color) = when (level) {
        ToolRiskLevel.SAFE -> stringResource(R.string.tools_risk_safe) to statusColors.success
        ToolRiskLevel.NORMAL -> stringResource(R.string.tools_risk_normal) to statusColors.warning
        ToolRiskLevel.HIGH -> stringResource(R.string.tools_risk_high) to statusColors.error
    }
    Surface(
        shape = MuseShapes.pill,
        color = color.copy(alpha = MuseAlpha.statusTint),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmallStrong,
            color = color,
            modifier = Modifier.padding(horizontal = MuseSpacing.mdTight, vertical = MuseSpacing.xs),
        )
    }
}
