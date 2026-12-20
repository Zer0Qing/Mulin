package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.terms.SessionTermEntity
import io.zer0.muse.data.terms.SessionTermStore
import io.zer0.muse.data.terms.SessionTerms
import io.zer0.muse.data.terms.TermPromotion
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 助手术语页：列出按助手汇总的候选/已确认术语，用户显式确认或提升为助手级。
 */
@Composable
fun SettingsSessionTermsPage(onBack: () -> Unit) {
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val store: SessionTermStore = koinInject()
    val settings: SettingsRepository = koinInject()
    val assistants: AssistantRepository = koinInject()
    var owner by remember { mutableStateOf<AssistantEntity?>(null) }
    var terms by remember { mutableStateOf<List<SessionTermEntity>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf<SessionTermEntity?>(null) }

    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }

    suspend fun refresh(): Boolean {
        return try {
            val assistantId = settings.defaultAssistantIdFlow.first()
            val assistant = assistants.getById(assistantId)?.takeIf { it.enabled }
            val loaded = if (assistant == null) {
                emptyList()
            } else {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    store.listByAssistantScope(assistantId).sortedWith(termOrder())
                }
            }
            owner = assistant
            terms = loaded
            failed = false
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("SessionTerms", "Could not load terms", e)
            failed = true
            false
        } finally {
            loading = false
        }
    }

    LaunchedEffect(retry) {
        loading = true
        refresh()
    }

    fun save(term: SessionTermEntity, promote: Boolean, meaning: String? = null) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                val currentId = settings.defaultAssistantIdFlow.first()
                if (term.assistantId != currentId || owner?.id != currentId || assistants.getById(currentId)?.enabled != true) {
                    MuseToast.show(localizedResources.getString(R.string.settings141_scope_owner_changed))
                    return@launch
                }
                val result = if (promote) {
                    store.promoteResult(term.id)
                } else if (store.confirm(term.id, meaning)) TermPromotion.Saved else TermPromotion.Missing
                when (result) {
                    TermPromotion.Conflict -> MuseToast.show(localizedResources.getString(R.string.settings_fix_term_conflict))
                    TermPromotion.Missing -> {
                        selected = null
                        MuseToast.show(localizedResources.getString(R.string.settings_fix_term_missing))
                        refresh()
                    }
                    TermPromotion.Saved -> {
                        selected = null
                        if (refresh()) {
                            val message = if (promote) {
                                R.string.settings_session_terms_toast_promoted
                            } else {
                                R.string.settings_session_terms_toast_confirmed
                            }
                            MuseToast.show(localizedResources.getString(message, term.term))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("SessionTerms", "Could not save term", e)
                MuseToast.show(localizedResources.getString(R.string.settings_fix_save_failed))
            } finally {
                saving = false
            }
        }
    }

    val sections = remember(terms) {
        terms.groupBy(::statusLabel).toSortedMap(compareBy { label ->
            when (label) {
                R.string.settings_session_terms_scope_candidate -> 0
                R.string.settings_session_terms_scope_confirmed -> 1
                R.string.settings_session_terms_scope_assistant -> 2
                else -> 3
            }
        })
    }
    SettingsSubPageScaffold(
        title = stringResource(SettingsDirectory.title(SettingsEntryId.SESSION_TERMS)),
        onBack = onBack,
        itemSpacing = MuseSpacing.xxs,
    ) {
        if (!loading && !failed) {
            stickyHeader(key = "terms_owner") {
                val assistant = owner
                Text(
                    text = if (assistant == null) {
                        stringResource(R.string.settings141_scope_default_missing)
                    } else {
                        val name = assistant.name.ifBlank { stringResource(R.string.settings_agent_unnamed_assistant) }
                        stringResource(R.string.settings141_scope_default_owner, name)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(vertical = MuseSpacing.md),
                )
            }
        }
        when {
            loading -> item(key = "terms_loading") {
                MuseLoadingState()
            }
            failed -> item(key = "terms_load_error") {
                MuseErrorStateBox(
                    message = stringResource(R.string.settings_fix_load_failed),
                    onRetry = { retry++ },
                )
            }
            owner == null -> Unit
            terms.isEmpty() -> item(key = "terms_empty") {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.xxxl),
                    contentAlignment = Alignment.Center,
                ) {
                    MuseEmptyState(
                        icon = MuseIcons.book,
                        title = stringResource(R.string.settings141_scope_terms_empty),
                    )
                }
            }
            else -> sections.forEach { (label, entries) ->
                item(key = "terms_group_$label") {
                    val term = entries.first()
                    Text(
                        text = if (label == R.string.settings_session_terms_scope_candidate) {
                            stringResource(R.string.settings_session_terms_awaiting, entries.size)
                        } else {
                            stringResource(statusLabel(term))
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = MuseSpacing.lg, bottom = MuseSpacing.xs)
                            .semantics { heading() },
                    )
                }
                items(entries, key = { term -> term.id }) { term ->
                    Ui106TermRow(
                        term = term,
                        enabled = !saving,
                        onOpen = { selected = term },
                        onConfirm = { save(term, false) },
                        onPromote = { save(term, true) },
                    )
                    if (term.id != entries.last().id) MuseDivider(startIndent = Dp.Hairline)
                }
            }
        }
    }

    selected?.let { term ->
        var meaning by rememberSaveable(term.id) { mutableStateOf(term.meaning.orEmpty()) }
        val clearSelection: () -> Unit = { if (!saving) selected = null }
        MuseDialog(
            onDismissRequest = clearSelection,
            title = term.term,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                    Text(stringResource(termScopeTitle(term)))
                    Text(
                        text = stringResource(R.string.settings_session_terms_occurrences, term.occurrences),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MuseTextField(
                        value = meaning,
                        onValueChange = { meaning = it },
                        label = { Text(stringResource(R.string.ui106_conversation_term_meaning)) },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!term.confirmed) {
                        Text(
                            text = stringResource(R.string.settings_session_terms_awaiting_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmEnabled = !saving && (meaning.isNotBlank() || term.meaning.isNullOrBlank()),
            confirmText = stringResource(if (term.confirmed) R.string.common_save else R.string.settings_session_terms_confirm),
            onConfirm = { save(term, false, meaning.trim().takeIf(String::isNotEmpty)) },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = clearSelection,
        )
    }
}

@Composable
private fun Ui106TermRow(
    term: SessionTermEntity,
    enabled: Boolean,
    onOpen: () -> Unit,
    onConfirm: () -> Unit,
    onPromote: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    MuseListItem(
        onClick = if (enabled) onOpen else null,
        headlineContent = { Text(term.term) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                Text(
                    text = term.meaning?.takeIf(String::isNotBlank)
                        ?: stringResource(R.string.settings_session_terms_no_meaning),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.settings141_scope_term_summary,
                        stringResource(termScopeTitle(term)),
                        stringResource(R.string.settings_session_terms_occurrences, term.occurrences),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent = {
            Box {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    onClick = { menuExpanded = true },
                    contentDescription = stringResource(R.string.settings_session_terms_manage),
                    size = MuseIconSizes.touchTarget,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    enabled = enabled,
                )
                MuseAnchoredMenu(
                    expanded = menuExpanded && enabled,
                    onDismissRequest = { menuExpanded = false },
                    alignEnd = true,
                ) {
                    MuseListItem(
                        onClick = {
                            menuExpanded = false
                            onConfirm()
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.check,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.settings_session_terms_confirm)) },
                    )
                    MuseListItem(
                        onClick = {
                            menuExpanded = false
                            onPromote()
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.arrowUp,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.settings_session_terms_promote)) },
                    )
                }
            }
        },
    )
}

internal fun termScopeTitle(term: SessionTermEntity): Int =
    if (term.scope == SessionTermEntity.SCOPE_ASSISTANT) R.string.settings_session_terms_scope_assistant
    else R.string.settings141_scope_term_session

private fun termOrder(): Comparator<SessionTermEntity> = compareByDescending<SessionTermEntity> { entity ->
    SessionTerms.awaitingConfirmation(entity.occurrences, entity.confirmed)
}.thenByDescending { it.scope == SessionTermEntity.SCOPE_ASSISTANT }
    .thenByDescending { it.occurrences }
    .thenByDescending { it.lastSeenAt }

private fun statusLabel(entity: SessionTermEntity): Int = when {
    entity.scope == SessionTermEntity.SCOPE_ASSISTANT -> R.string.settings_session_terms_scope_assistant
    entity.confirmed -> R.string.settings_session_terms_scope_confirmed
    // 「待确认」这个词只能留给真正达到确认阈值、会被计入分组标题的条目。
    // 未达阈值（出现次数还不够）以前也写「待确认」，于是标题显示 0 条、列表里却有 6 条待确认。
    SessionTerms.awaitingConfirmation(entity.occurrences, entity.confirmed) ->
        R.string.settings_session_terms_scope_candidate
    else -> R.string.settings_session_terms_scope_pending
}
