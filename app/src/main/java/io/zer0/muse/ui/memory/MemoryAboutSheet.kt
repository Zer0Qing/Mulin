package io.zer0.muse.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.R
import io.zer0.muse.data.UserProfile
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch

@Composable
internal fun MemoryAboutSheet(
    viewModel: MemoryViewModel,
    owner: MemoryScopeKey,
    scopeLabel: String,
    state: MemoryUiState,
    onEditProfile: (() -> Unit)?,
    onOpenPreferences: (() -> Unit)?,
    onInspectFact: (FactStore.Fact) -> Unit,
    onOpenMessage: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val profile by viewModel.savedUserProfile.collectAsState(initial = null)
    val job = rememberCoroutineScope()
    var refresh by remember(owner) { mutableStateOf(0) }
    var failed by remember(owner) { mutableStateOf(false) }
    var writing by remember(owner) { mutableStateOf(false) }
    var proposal by remember(owner) { mutableStateOf<MemoryImpression?>(null) }
    var reject by remember(owner) { mutableStateOf<MemoryImpression?>(null) }
    var revoke by remember(owner) { mutableStateOf<FactStore.Fact?>(null) }
    val page by produceState<MemoryImpressionPage?>(null, owner, refresh, state.factItems, state.summaryItems) {
        value = resultOf { checkNotNull(viewModel.loadImpressions(owner)) }
            .onError { _, error ->
                Logger.w("MemoryAbout", "Could not load impression review", error)
                failed = true
            }.getOrNull()
    }
    fun submit(action: suspend () -> Boolean) {
        if (writing) return
        writing = true
        failed = false
        job.launch {
            val success = resultOf { action() }.onError { _, error -> Logger.w("MemoryAbout", "Could not update impression", error) }
                .getOrNull() == true
            writing = false
            failed = !success
            if (success) {
                proposal = null
                reject = null
                revoke = null
                refresh += 1
            }
        }
    }
    MuseBottomSheet(
        onDismissRequest = { if (!writing) onDismiss() },
        headerContent = { Ui106MemoryHeading(R.string.ui106_memory_about) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            MemoryAboutProfile(profile?.profile, onEditProfile)
            if (onOpenPreferences != null) {
                Ui106MemoryPanel {
                    Ui106MemoryRow(stringResource(R.string.ui107_preference_title), MuseIcons.sliders, onOpenPreferences)
                }
            }
            Ui106MemoryHeading(R.string.ui107_memory_impressions)
            Text(scopeLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (failed) {
                Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
                Ui106MemoryRow(stringResource(R.string.common_retry), MuseIcons.history, onClick = {
                    failed = false
                    refresh += 1
                })
            }
            val current = page
            if (current == null) {
                if (!failed) MuseLoadingState()
            } else {
                if (current.pending.isEmpty() && current.confirmed.isEmpty()) {
                    Text(stringResource(R.string.ui107_memory_no_impressions), style = MaterialTheme.typography.bodyMedium)
                }
                current.pending.forEach { item ->
                    Ui106MemoryPanel {
                        Column {
                            Ui106MemoryRow(item.content, MuseIcons.messages, { proposal = item },
                                supporting = stringResource(R.string.ui107_memory_pending_in, item.sessionTitle))
                            Ui106MemoryRow(stringResource(R.string.ui107_memory_dismiss), MuseIcons.trash, { reject = item })
                        }
                    }
                }
                current.confirmed.forEach { fact ->
                    Ui106MemoryPanel {
                        Column {
                            Ui106MemoryRow(fact.fact, MuseIcons.check, { onInspectFact(fact) },
                                supporting = stringResource(R.string.ui107_memory_confirmed))
                            Ui106MemoryRow(stringResource(R.string.ui107_memory_revoke), MuseIcons.trash, { revoke = fact })
                        }
                    }
                }
            }
            if (state.compiledMarkdown.isNotBlank()) {
                Ui106MemoryHeading(R.string.ui107_memory_compiled)
                MemorySummaryCard(markdown = state.compiledMarkdown)
            }
        }
    }
    proposal?.let { item ->
        MemoryImpressionDialog(
            item = item, scopeLabel = scopeLabel, writing = writing, failed = failed,
            onOpenSource = {
                if (!writing) job.launch {
                    val current = resultOf { viewModel.impressionEvidenceIsCurrent(item) }
                        .onError { _, error -> Logger.w("MemoryAbout", "Could not verify impression evidence", error) }.getOrNull()
                    if (current == true) {
                        onDismiss()
                        onOpenMessage(item.sessionId, item.evidence.messageId)
                    } else {
                        failed = true
                    }
                }
            },
            onDismiss = { if (!writing) proposal = null },
            onConfirm = { text -> submit { viewModel.reviewImpression(item, ImpressionReview.Confirm(text)) } },
        )
    }
    reject?.let { item ->
        MemoryImpressionRemovalDialog(false, writing, failed, { reject = null }) {
            submit { viewModel.reviewImpression(item, ImpressionReview.Dismiss) }
        }
    }
    revoke?.let { fact ->
        MemoryImpressionRemovalDialog(true, writing, failed, { revoke = null }) {
            submit { viewModel.revokeImpression(MemoryViewModel.RevisionTarget(fact.id, owner.scope, owner.spaceId), fact.fact) }
        }
    }
}

@Composable
private fun MemoryAboutProfile(profile: UserProfile?, onEdit: (() -> Unit)?) {
    Ui106MemoryPanel {
        Column(Modifier.padding(MuseSpacing.md), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Ui106MemoryHeading(R.string.ui107_memory_profile)
            val fields = listOfNotNull(profile?.userNickName, profile?.bio, profile?.professionField, profile?.interests)
                .filter(String::isNotBlank)
            if (fields.isEmpty()) {
                Text(stringResource(R.string.ui107_memory_profile_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                fields.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
            if (onEdit != null) {
                Ui106MemoryRow(stringResource(R.string.settings141_scope_edit_profile), MuseIcons.edit, onEdit)
            }
        }
    }
}

@Composable
private fun MemoryImpressionDialog(
    item: MemoryImpression,
    scopeLabel: String,
    writing: Boolean,
    failed: Boolean,
    onOpenSource: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(item) { mutableStateOf(item.content) }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ui107_memory_impressions),
        confirmText = stringResource(
            if (text.trim() == item.content) R.string.ui107_memory_confirm else R.string.ui107_memory_correct,
        ),
        confirmEnabled = !writing && text.isNotBlank(),
        onConfirm = { onConfirm(text.trim()) },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(stringResource(R.string.ui107_memory_confirm_scope, scopeLabel))
                MuseTextField(
                    value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(),
                    enabled = !writing, label = { Text(stringResource(R.string.ui107_memory_impression_label)) },
                )
                Text(item.evidence.text, style = MaterialTheme.typography.bodyMedium)
                if (!writing) Ui106MemoryRow(stringResource(R.string.memory_open_conversation), MuseIcons.messages, onOpenSource)
                if (failed) Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
private fun MemoryImpressionRemovalDialog(
    isRevoke: Boolean,
    writing: Boolean,
    failed: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val title = stringResource(if (isRevoke) R.string.ui107_memory_revoke else R.string.ui107_memory_dismiss)
    MuseDialog(
        onDismissRequest = { if (!writing) onDismiss() },
        title = title, confirmText = title, onConfirm = onConfirm, confirmEnabled = !writing, destructive = true,
        content = {
            Text(stringResource(if (isRevoke) R.string.ui107_memory_revoke_detail else R.string.ui107_memory_dismiss_detail))
            if (failed) Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
        },
    )
}
