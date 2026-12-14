package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill

internal data class Ui106BotStatusProgress(val completed: Int, val total: Int)

internal data class Ui106BotStatusItem(
    val id: String,
    val kind: ConversationStatusKind,
    val title: String,
    val note: String? = null,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
    val progress: Ui106BotStatusProgress? = null,
    val evidence: String? = null,
    val showInHeader: Boolean = true,
    val headerLabel: String? = null,
) {
    val requiresAttention: Boolean get() = kind == ConversationStatusKind.ACTION
}

@Stable
internal class Ui106BotStatusState {
    var panel by mutableStateOf<Panel?>(null)
        private set
    private var selectedId by mutableStateOf<String?>(null)
    private var hiddenIds by mutableStateOf(emptySet<String>())

    sealed interface Panel {
        data object All : Panel
        data class Current(val id: String) : Panel
    }

    fun visible(items: List<Ui106BotStatusItem>, hiddenKinds: Set<String>): List<Ui106BotStatusItem> =
        items.filter { it.requiresAttention || it.id !in hiddenIds && it.kind.name !in hiddenKinds }
            .sortedBy { !it.requiresAttention }

    fun hidden(items: List<Ui106BotStatusItem>): List<Ui106BotStatusItem> =
        items.filter { !it.requiresAttention && it.id in hiddenIds }

    fun current(visible: List<Ui106BotStatusItem>): Ui106BotStatusItem? =
        visible.firstOrNull { it.requiresAttention }
            ?: visible.firstOrNull { it.id == selectedId }
            ?: visible.firstOrNull()

    fun retainWorkingSelection(visible: List<Ui106BotStatusItem>) {
        if (visible.none { !it.requiresAttention && it.id == selectedId }) {
            selectedId = visible.firstOrNull { !it.requiresAttention }?.id
        }
    }

    fun openAll() {
        panel = Panel.All
    }

    fun openCurrent(item: Ui106BotStatusItem) {
        selectedId = item.id
        panel = Panel.Current(item.id)
    }

    fun close() {
        panel = null
    }

    fun hide(item: Ui106BotStatusItem) {
        if (item.requiresAttention) return
        hiddenIds = hiddenIds + item.id
        if ((panel as? Panel.Current)?.id == item.id) openAll()
    }

    fun restore(item: Ui106BotStatusItem) {
        hiddenIds = hiddenIds - item.id
    }
}

internal const val AGENT_STATUS_CURRENT_TAG = "agent-status-current"
internal const val AGENT_STATUS_ALL_TAG = "agent-status-all"
internal const val AGENT_STATUS_SURFACE_TAG = "agent-status-surface"

private data class BotStatusCapsuleContent(
    val kind: ConversationStatusKind,
    val label: String,
    val subject: String?,
    val progress: Ui106BotStatusProgress?,
    val extraCount: Int,
)

@Composable
internal fun AgentStatusCapsule(
    item: Ui106BotStatusItem?,
    count: Int,
    onOpen: (Ui106BotStatusItem) -> Unit,
    onOpenAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = item?.let {
        val label = it.headerLabel ?: it.note ?: it.title
        BotStatusCapsuleContent(
            kind = it.kind,
            label = label,
            subject = it.title.takeUnless { title -> title == label },
            progress = it.progress,
            extraCount = (count - 1).coerceAtLeast(0),
        )
    }
    var exitingContent by remember { mutableStateOf(content) }
    SideEffect { if (content != null) exitingContent = content }
    val primaryAction = if (item != null) {
        Modifier.testTag(AGENT_STATUS_CURRENT_TAG)
            .clip(MuseShapes.pill)
            .clickable(
                role = Role.Button,
                onClickLabel = item.actionLabel.takeIf { item.requiresAttention }
                    ?: stringResource(R.string.ui106_botstatus_current),
                onClick = { onOpen(item) },
            )
    } else {
        Modifier
    }
    val reducedMotion = MuseMotion.isReducedMotion()
    AnimatedVisibility(
        visible = content != null,
        enter = if (reducedMotion) EnterTransition.None else MuseMotion.expandFadeEnter(),
        exit = if (reducedMotion) ExitTransition.None else MuseMotion.expandFadeExit(),
        modifier = modifier.fillMaxWidth(),
    ) {
        val shown = content ?: exitingContent ?: return@AnimatedVisibility
        val colors = MaterialTheme.colorScheme
        // The disappearing surface keeps its geometry during the transition and releases input immediately.
        val access = if (item != null) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Box(
            Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen).then(access),
            contentAlignment = Alignment.Center,
        ) {
            Box {
                Box(
                    Modifier.matchParentSize()
                        .padding(vertical = MuseSpacing.sm)
                        .testTag(AGENT_STATUS_SURFACE_TAG)
                        .shadow(MuseElevation.low, MuseShapes.pill)
                        .background(colors.surface, MuseShapes.pill)
                        .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.pill),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BotStatusCapsulePrimary(shown, Modifier.weight(1f, fill = false).then(primaryAction))
                    if (shown.extraCount > 0) {
                        VerticalDivider(
                            modifier = Modifier.height(MuseIconSizes.iconSmallTiny),
                            thickness = MuseBorderWidth.hairline,
                        )
                        BotStatusCapsuleMore(shown.extraCount, onOpenAll.takeIf { item != null })
                    }
                }
            }
        }
    }
}

@Composable
private fun BotStatusCapsulePrimary(content: BotStatusCapsuleContent, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val attention = content.kind == ConversationStatusKind.ACTION
    val progressLabel = content.progress?.let { stringResource(R.string.mu317_newplan_progress, it.completed, it.total) }
    BoxWithConstraints(
        modifier = modifier.sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.md),
        contentAlignment = Alignment.Center,
    ) {
        val stackTitle = content.subject?.let { title ->
            val measurer = rememberTextMeasurer()
            val primaryWidth = measurer.measure(content.label, typography.labelMediumStrong, maxLines = 1).size.width
            val titleWidth = measurer.measure(title, typography.labelMedium, maxLines = 1).size.width
            val progressWidth = progressLabel?.let { measurer.measure(it, typography.labelMedium, maxLines = 1).size.width } ?: 0
            with(LocalDensity.current) {
                // Leave a useful title fragment on the first line or give it its own line.
                val titleSpace = minOf(titleWidth, MuseIconSizes.touchTarget.roundToPx())
                val spacing = MuseSpacing.xs * if (progressLabel == null) 2 else 3
                primaryWidth + titleSpace + progressWidth + (MuseIconSizes.iconSmallTiny + spacing).roundToPx() > constraints.maxWidth
            }
        } == true
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (attention) MuseIcons.shield else content.kind.icon,
                contentDescription = null,
                modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                tint = if (attention) MaterialTheme.accentColors.accent else colors.onSurfaceVariant,
            )
            Column(Modifier.weight(1f, fill = false)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = content.label,
                        modifier = if (content.subject != null && !stackTitle) {
                            Modifier.widthIn(max = MusePaddings.maxInlineWidth)
                        } else {
                            Modifier.weight(1f, fill = false)
                        },
                        color = colors.onSurface,
                        style = typography.labelMediumStrong,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (content.subject != null && !stackTitle) {
                        BotStatusCapsuleSubject(
                            content.subject,
                            modifier = Modifier.weight(1f, fill = false).widthIn(max = MusePaddings.maxInlineWidth),
                        )
                    }
                    if (content.progress != null && progressLabel != null) {
                        val description = stringResource(
                            R.string.ui106_botstatus_steps,
                            content.progress.completed,
                            content.progress.total,
                        )
                        Text(
                            text = progressLabel,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
                            color = colors.onSurfaceVariant,
                            style = typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
                if (stackTitle && content.subject != null) {
                    BotStatusCapsuleSubject(content.subject)
                }
            }
        }
    }
}

@Composable
private fun BotStatusCapsuleSubject(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun BotStatusCapsuleMore(count: Int, onOpen: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val description = pluralStringResource(R.plurals.chat_status_remaining, count, count)
    val action = if (onOpen != null) {
        Modifier.testTag(AGENT_STATUS_ALL_TAG)
            .clip(MuseShapes.pill)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.ui106_botstatus_all),
                onClick = onOpen,
            )
    } else {
        Modifier
    }
    Row(
        modifier = action.sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.md),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.ui106_botstatus_more, count),
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMediumStrong,
            maxLines = 1,
        )
        Icon(
            MuseIcons.chevronRight,
            contentDescription = null,
            modifier = Modifier.size(MuseIconSizes.iconTiny),
            tint = colors.onSurfaceVariant,
        )
    }
}
