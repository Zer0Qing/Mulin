package io.zer0.muse.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePageWidths
import io.zer0.muse.ui.theme.MuseSpacing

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
    when (panel) {
        InterestPanel.LIST -> MuseSelectionSheet(title = title, onDismissRequest = onDismiss) {
            when {
                state.failed -> Text(stringResource(R.string.ui107_interests_load_failed))
                !state.ready -> MuseSpinner()
                scope == null || profile == null -> Text(stringResource(R.string.daily_briefing_no_assistants))
                else -> {
                    BriefingAction(assistants.getValue(scope.assistantId), trailing = MuseIcons.chevronRight) {
                        panel = InterestPanel.ASSISTANTS
                    }
                    InterestSwitch(stringResource(R.string.ui107_interests_enabled), profile.enabled, busy) { enabled ->
                        runEdit { interests.setEnabled(scope, enabled) }
                    }
                    BriefingAction(stringResource(R.string.ui107_interests_add), trailing = MuseIcons.chevronRight) {
                        panel = InterestPanel.CREATE
                    }
                    if (profile.topics.isEmpty()) Text(stringResource(R.string.ui107_interests_empty))
                    profile.topics.forEach { entry ->
                        key(entry.id) {
                            BriefingRule(MaterialTheme.colorScheme.outlineVariant)
                            BriefingAction(interestName(entry), trailing = MuseIcons.chevronRight) {
                                topicId = entry.id
                                panel = InterestPanel.TOPIC
                            }
                            val status = when {
                                entry.blocked -> R.string.ui107_interests_blocked
                                entry.reducedUntil > System.currentTimeMillis() -> R.string.ui107_interests_reduced
                                entry.webGrant != null -> R.string.ui107_interests_web_allowed
                                else -> null
                            }
                            if (status != null) Text(
                                stringResource(status),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        InterestPanel.ASSISTANTS -> MuseSelectionSheet(
            title = stringResource(R.string.ui107_interests_assistant),
            onDismissRequest = backToList,
        ) {
            assistants.forEach { (id, name) ->
                BriefingAction(name, trailing = if (id == assistantId) MuseIcons.check else MuseIcons.chevronRight) {
                    selected = id
                    panel = InterestPanel.LIST
                }
            }
        }
        InterestPanel.TOPIC -> if (topic != null && scope != null && profile != null) {
            val reduced = topic.reducedUntil > System.currentTimeMillis()
            MuseSelectionSheet(title = interestName(topic), onDismissRequest = backToList) {
                if (topic.keywords.isNotEmpty()) Text(
                    topic.keywords.joinToString(stringResource(R.string.ui107_interests_keyword_separator)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BriefingAction(stringResource(R.string.ui107_interests_edit), trailing = MuseIcons.chevronRight, enabled = !busy) {
                    panel = InterestPanel.EDIT
                }
                InterestSwitch(stringResource(R.string.ui107_interests_reduce), reduced, busy) {
                    runEdit {
                        interests.setReduced(scope, topic.id, it, System.currentTimeMillis())
                        if (!it && topic.name.isEmpty() && !topic.blocked) backToList()
                    }
                }
                InterestSwitch(stringResource(R.string.ui107_interests_block), topic.blocked, busy) {
                    runEdit {
                        interests.setBlocked(scope, topic.id, it)
                        if (!it && topic.name.isEmpty() && !reduced) backToList()
                    }
                }
                if (profile.enabled && !topic.blocked && topic.keywords.isNotEmpty()) {
                    InterestSwitch(stringResource(R.string.ui107_interests_web), topic.webGrant != null, busy) {
                        if (it) panel = InterestPanel.GRANT
                        else runEdit { interests.setWebAccess(scope, topic, permitted = false) }
                    }
                    if (topic.webGrant != null) Ui107WebTopicAction(spaceId, scope.assistantId, topic.id)
                }
                MuseTextAction(
                    stringResource(R.string.ui107_interests_delete),
                    onClick = { panel = InterestPanel.DELETE },
                    enabled = !busy,
                    destructive = true,
                )
            }
        } else {
            MuseSelectionSheet(title = title, onDismissRequest = backToList) {
                Text(stringResource(R.string.ui107_interests_topic_unavailable))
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
private fun InterestSwitch(label: String, checked: Boolean, busy: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        MuseSwitch(checked = checked, onCheckedChange = onChange.takeUnless { busy }, contentDescription = label)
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
        Text(practice.question, color = color, style = MaterialTheme.typography.bodyMedium)
        practice.answer?.takeIf(String::isNotBlank)?.let { answer ->
            if (reveal) {
                Text(answer, color = color, style = MaterialTheme.typography.bodyMedium)
            } else {
                MuseTextAction(stringResource(R.string.ui107_interests_reveal), onClick = { reveal = true }, enabled = interactive)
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
        val useColumns = maxWidth >= MusePageWidths.quickCapture && supportsColumns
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
    val background = if (selected) modifier.background(MuseActionColors.container) else modifier
    val contentColor = if (selected) MuseActionColors.content else color
    Column(background.padding(MuseSpacing.xs)) {
        Text(heading, color = contentColor, style = MaterialTheme.typography.labelMedium)
        Text(value, color = contentColor, style = MaterialTheme.typography.bodyMedium)
    }
}
