package io.zer0.muse.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.BriefingArticle
import io.zer0.muse.data.DAILY_INTEREST_KEYWORDS_LIMIT
import io.zer0.muse.data.DAILY_INTEREST_NAME_LIMIT
import io.zer0.muse.data.Ui107DailyInterestScope
import io.zer0.muse.data.Ui107DailyInterestState
import io.zer0.muse.data.Ui107DailyInterestTopic
import io.zer0.muse.data.Ui107DailyInterests
import io.zer0.muse.data.normalizeInterest
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionGroup
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.semiLarge

private enum class InterestPanel { LIST, ASSISTANTS, TOPIC, EDIT, CREATE, DELETE, GRANT }

@Composable
internal fun Ui107DailyInterestManager(
    spaceId: String,
    initialAssistantId: String?,
    assistants: Map<String, String>,
    interests: Ui107DailyInterests,
    state: Ui107DailyInterestState,
    busy: Boolean,
    onDismiss: () -> Unit,
    runEdit: (suspend () -> Unit) -> Unit,
) {
    var selected by rememberSaveable(spaceId) { mutableStateOf(initialAssistantId ?: assistants.keys.firstOrNull()) }
    val assistantId = selected?.takeIf(assistants::containsKey) ?: assistants.keys.firstOrNull()
    val scope = assistantId?.let { Ui107DailyInterestScope(spaceId, it) }
    val profile = scope?.let { state.profile(it.spaceId, it.assistantId) }
    var panel by rememberSaveable(spaceId) { mutableStateOf(InterestPanel.LIST) }
    var topicId by rememberSaveable(scope) { mutableStateOf<String?>(null) }
    val topic = topicId?.let { profile?.topic(it) }
    val backToList = { panel = InterestPanel.LIST }
    val backToTopic = { panel = InterestPanel.TOPIC }
    val title = stringResource(R.string.ui107_interests_manage)
    val colors = MaterialTheme.colorScheme
    when (panel) {
        InterestPanel.LIST -> MuseSelectionSheet(title = title, onDismissRequest = onDismiss) {
            when {
                state.failed -> Text(
                    stringResource(R.string.ui107_interests_load_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                !state.ready -> Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.lg),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseSpinner()
                }
                scope == null || profile == null -> Text(
                    stringResource(R.string.daily_briefing_no_assistants),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                else -> {
                    MuseSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MuseShapes.semiLarge,
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            InterestNavRow(
                                title = stringResource(R.string.ui107_interests_assistant),
                                value = assistants.getValue(scope.assistantId),
                                onClick = { panel = InterestPanel.ASSISTANTS },
                            )
                            MuseDivider(startIndent = MuseSpacing.md)
                            InterestSwitch(stringResource(R.string.ui107_interests_enabled), profile.enabled, busy) { enabled ->
                                runEdit { interests.setEnabled(scope, enabled) }
                            }
                            MuseDivider(startIndent = MuseSpacing.md)
                            InterestNavRow(
                                title = stringResource(R.string.ui107_interests_add),
                                onClick = { panel = InterestPanel.CREATE },
                            )
                        }
                    }
                    if (profile.topics.isEmpty()) {
                        Text(
                            stringResource(R.string.ui107_interests_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
                        )
                    } else {
                        MuseSurface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MuseShapes.semiLarge,
                            color = colors.surfaceContainerLow,
                            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                profile.topics.forEachIndexed { index, entry ->
                                    key(entry.id) {
                                        if (index > 0) MuseDivider(startIndent = MuseSpacing.md)
                                        val status = when {
                                            entry.blocked -> R.string.ui107_interests_blocked
                                            entry.reducedUntil > System.currentTimeMillis() -> R.string.ui107_interests_reduced
                                            entry.webGrant != null -> R.string.ui107_interests_web_allowed
                                            else -> null
                                        }
                                        InterestNavRow(
                                            title = interestName(entry),
                                            subtitle = status?.let { stringResource(it) }, // essential: 话题动态状态
                                            onClick = {
                                                topicId = entry.id
                                                panel = InterestPanel.TOPIC
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        InterestPanel.ASSISTANTS -> MuseSelectionSheet(
            title = stringResource(R.string.ui107_interests_assistant),
            onDismissRequest = backToList,
        ) {
            MuseSelectionGroup {
                assistants.forEach { (id, name) ->
                    MuseChoiceRow(title = name, selected = id == assistantId) {
                        selected = id
                        panel = InterestPanel.LIST
                    }
                }
            }
        }
        InterestPanel.TOPIC -> if (topic != null && scope != null && profile != null) {
            val reduced = topic.reducedUntil > System.currentTimeMillis()
            MuseSelectionSheet(
                title = interestName(topic),
                subtitle = topic.keywords.takeIf { it.isNotEmpty() } // essential: 话题关键词摘要
                    ?.joinToString(stringResource(R.string.ui107_interests_keyword_separator)),
                onDismissRequest = backToList,
            ) {
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.semiLarge,
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        InterestNavRow(
                            title = stringResource(R.string.ui107_interests_edit),
                            enabled = !busy,
                            onClick = { panel = InterestPanel.EDIT },
                        )
                        MuseDivider(startIndent = MuseSpacing.md)
                        InterestSwitch(stringResource(R.string.ui107_interests_reduce), reduced, busy) {
                            runEdit {
                                interests.setReduced(scope, topic.id, it, System.currentTimeMillis())
                                if (!it && topic.name.isEmpty() && !topic.blocked) backToList()
                            }
                        }
                        MuseDivider(startIndent = MuseSpacing.md)
                        InterestSwitch(stringResource(R.string.ui107_interests_block), topic.blocked, busy) {
                            runEdit {
                                interests.setBlocked(scope, topic.id, it)
                                if (!it && topic.name.isEmpty() && !reduced) backToList()
                            }
                        }
                        if (profile.enabled && !topic.blocked && topic.keywords.isNotEmpty()) {
                            MuseDivider(startIndent = MuseSpacing.md)
                            InterestSwitch(stringResource(R.string.ui107_interests_web), topic.webGrant != null, busy) {
                                if (it) panel = InterestPanel.GRANT
                                else runEdit { interests.setWebAccess(scope, topic, permitted = false) }
                            }
                        }
                    }
                }
                if (profile.enabled && !topic.blocked && topic.keywords.isNotEmpty() && topic.webGrant != null) {
                    Ui107WebTopicAction(spaceId, scope.assistantId, topic.id)
                }
                MuseDivider(startIndent = 0.dp)
                MuseCapsuleButton(
                    text = stringResource(R.string.ui107_interests_delete),
                    onClick = { panel = InterestPanel.DELETE },
                    enabled = !busy,
                    destructive = true,
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                )
            }
        } else {
            MuseSelectionSheet(title = title, onDismissRequest = backToList) {
                Text(
                    stringResource(R.string.ui107_interests_topic_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        InterestPanel.EDIT, InterestPanel.CREATE -> if (scope != null && profile != null) {
            val existing = topic.takeIf { panel == InterestPanel.EDIT }
            val back = if (panel == InterestPanel.CREATE) backToList else backToTopic
            InterestEditor(
                topic = existing,
                topics = profile.topics,
                busy = busy,
                onDismiss = back,
                onSave = { name, terms ->
                    runEdit {
                        interests.saveTopic(scope, existing?.id, name, terms)
                        back()
                    }
                },
            )
        }
        InterestPanel.DELETE -> if (scope != null && topic != null) MuseDialog(
            onDismissRequest = backToTopic,
            title = stringResource(R.string.ui107_interests_delete),
            confirmText = stringResource(R.string.ui107_interests_delete),
            confirmEnabled = !busy,
            destructive = true,
            onConfirm = { runEdit { interests.remove(scope, topic.id); backToList() } },
            content = { Text(stringResource(R.string.ui107_interests_delete_message, interestName(topic))) },
        )
        InterestPanel.GRANT -> if (scope != null && topic != null) {
            val terms = topic.keywords.joinToString(stringResource(R.string.ui107_interests_keyword_separator))
            MuseDialog(
                onDismissRequest = backToTopic,
                title = stringResource(R.string.ui107_interests_web),
                confirmText = stringResource(R.string.ui107_interests_web_allow),
                confirmEnabled = !busy && profile?.enabled == true && !topic.blocked && terms.isNotBlank(),
                onConfirm = { runEdit { interests.setWebAccess(scope, topic, permitted = true); backToTopic() } },
                content = { Text(stringResource(R.string.ui107_interests_web_message, terms)) },
            )
        }
    }
}

@Composable
internal fun interestName(topic: Ui107DailyInterestTopic): String =
    topic.name.ifBlank { stringResource(R.string.ui107_interests_suggested) }

@Composable
private fun InterestNavRow(
    title: String,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = MuseIcons.chevronRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
        )
    }
}

@Composable
private fun InterestSwitch(label: String, checked: Boolean, busy: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget)
            .toggleable(value = checked, enabled = !busy, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MuseSwitch(
            checked = checked,
            onCheckedChange = null,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun InterestEditor(
    topic: Ui107DailyInterestTopic?,
    topics: List<Ui107DailyInterestTopic>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var name by rememberSaveable(topic?.id) { mutableStateOf(topic?.name.orEmpty()) }
    var terms by rememberSaveable(topic?.id) { mutableStateOf(topic?.keywords.orEmpty().joinToString(", ")) }
    val duplicate = topics.any {
        it.id != topic?.id && it.name.isNotBlank() && normalizeInterest(it.name) == normalizeInterest(name)
    }
    val editing = topic != null
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (editing) R.string.ui107_interests_edit else R.string.ui107_interests_add),
        confirmText = stringResource(R.string.ui107_interests_save),
        confirmEnabled = !busy && name.isNotBlank() && !duplicate,
        onConfirm = { onSave(name, terms) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                MuseTextField(
                    value = name,
                    onValueChange = { name = it.take(DAILY_INTEREST_NAME_LIMIT) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ui107_interests_name)) },
                    isError = duplicate,
                    supportingText = if (duplicate) {
                        { Text(stringResource(R.string.ui107_interests_duplicate)) }
                    } else null,
                    singleLine = true,
                )
                MuseTextField(
                    value = terms,
                    onValueChange = { terms = it.take(DAILY_INTEREST_KEYWORDS_LIMIT) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ui107_interests_keywords)) },
                    supportingText = { Text(stringResource(R.string.ui107_interests_keyword_help)) },
                    maxLines = 4,
                )
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui107DailyArticleExtras(article: BriefingArticle?, color: Color, interactive: Boolean = true, selectable: Boolean = true) {
    val comparison = article?.comparison?.takeIf { it.isValid() }
    if (comparison != null) {
        var selectedColumn by remember(comparison) { mutableStateOf<Int?>(null) }
        Text(
            stringResource(R.string.ui107_interests_comparison),
            style = MaterialTheme.typography.titleSmall,
            color = color,
            modifier = Modifier.semantics { heading() },
        )
        if (selectable) {
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                comparison.columns.forEachIndexed { index, label ->
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        selected = selectedColumn == index,
                        onClick = { selectedColumn = index.takeUnless { selectedColumn == index } },
                        label = label,
                        enabled = interactive,
                    )
                }
            }
            SelectionContainer { BriefingComparisonRows(comparison.columns, comparison.rows, color, selectedColumn) }
        } else {
            BriefingComparisonRows(comparison.columns, comparison.rows, color, selectedColumn, paper = true)
        }
    }
    article?.practice?.let { practice ->
        var reveal by remember(practice) { mutableStateOf(false) }
        val colors = MaterialTheme.colorScheme
        MuseSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = MuseShapes.semiLarge,
            color = colors.surfaceContainer,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(practice.question, color = color, style = MaterialTheme.typography.titleSmall)
                practice.answer?.takeIf(String::isNotBlank)?.let { answer ->
                    if (reveal) {
                        MuseDivider(startIndent = 0.dp)
                        Text(answer, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        MuseCapsuleButton(
                            text = stringResource(R.string.ui107_interests_reveal),
                            onClick = { reveal = true },
                            enabled = interactive,
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Medium,
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefingComparisonRows(
    columns: List<String>,
    rows: List<List<String>>,
    color: Color,
    selected: Int?,
    paper: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val supportsColumns = if (paper) briefingPaperAllowsColumns() else LocalDensity.current.fontScale <= 1.3f
        val useColumns = ((maxWidth >= MusePageWidths.quickCapture && columns.size <= 2) || maxWidth >= MusePageWidths.list) &&
            supportsColumns
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            rows.forEach { cells ->
                BriefingRule(MaterialTheme.colorScheme.outlineVariant)
                val pairs = columns.zip(cells)
                if (useColumns) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        pairs.forEachIndexed { index, (heading, value) ->
                            ComparisonCell(heading, value, color, selected == index, Modifier.weight(1f))
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        pairs.forEachIndexed { index, (heading, value) ->
                            ComparisonCell(heading, value, color, selected == index, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComparisonCell(heading: String, value: String, color: Color, selected: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    val styled = if (selected) {
        modifier
            .clip(MuseShapes.small)
            .background(colors.surfaceContainer)
            .border(MuseBorderWidth.hairline, accent, MuseShapes.small)
    } else {
        modifier.clip(MuseShapes.small)
    }
    Column(
        styled.padding(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        Text(
            heading,
            color = if (selected) accent else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmallStrong,
        )
        Text(value, color = color, style = MaterialTheme.typography.bodyMedium)
    }
}
