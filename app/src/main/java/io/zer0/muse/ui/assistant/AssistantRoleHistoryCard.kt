package io.zer0.muse.ui.assistant

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantRoleProfile
import io.zer0.muse.data.assistant.roleProfile
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private data class RoleRestore(
    val id: Long,
    val profile: AssistantRoleProfile,
    val expected: AssistantRoleProfile,
    val generation: Long,
)

@Composable
internal fun AssistantRoleHistoryCard(assistant: AssistantEntity, canRestore: Boolean) {
    val repo: AssistantRepository = koinInject()
    val revisions by remember(repo, assistant.id) { repo.observeRoleRevisions(assistant.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var browsingGeneration by remember(assistant.id) { mutableStateOf<Long?>(null) }
    var restore by remember(assistant.id) { mutableStateOf<RoleRestore?>(null) }
    var saving by remember(assistant.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    val title = stringResource(R.string.assistant_role_history)

    CardGroup {
        item(
            onClick = { browsingGeneration = ProcessWriteGate.generation },
            headlineContent = { Text(title) },
            supportingContent = {
                if (revisions.isNotEmpty()) {
                    val lastChanged = revisions.maxOf { it.replacedAt }
                    Text(DateUtils.formatDateTime(context, lastChanged, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME))
                }
            },
            trailingContent = { ChevronRight() },
        )
    }
    browsingGeneration?.let { generation ->
        MuseSelectionSheet(title = title, onDismissRequest = { browsingGeneration = null }) {
            Column {
                if (revisions.isEmpty()) Text(stringResource(R.string.assistant_role_history_empty))
                revisions.forEach { revision ->
                    val profile = remember(revision.profileJson) {
                        try {
                            AppJson.decodeFromString<AssistantRoleProfile>(revision.profileJson)
                        } catch (error: IllegalArgumentException) {
                            io.zer0.common.Logger.w("AssistantRoleHistory", "Cannot read revision ${revision.id}", error)
                            // Keep other revisions usable if this single row is unreadable.
                            null
                        }
                    }
                    val replacedAt = DateUtils.formatDateTime(
                        context,
                        revision.replacedAt,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
                    )
                    MuseListItem(
                        onClick = profile?.let { entry ->
                            {
                                browsingGeneration = null
                                restore = RoleRestore(revision.id, entry, assistant.roleProfile(), generation)
                            }
                        },
                        headlineContent = { Text(profile?.name ?: stringResource(R.string.assistant_role_history_unreadable)) },
                        supportingContent = { Text(replacedAt) },
                    )
                }
            }
        }
    }
    restore?.let { selection ->
        MuseDialog(
            title = stringResource(R.string.assistant_role_history_restore),
            onDismissRequest = { if (!saving) restore = null },
            onDismiss = { if (!saving) restore = null },
            content = {
                Column {
                    val preview = selection.profile.spokenInstructions()
                    Text(preview, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(
                            if (canRestore) R.string.assistant_role_history_restore_hint else R.string.assistant_edit_finish_before_restore,
                        ),
                    )
                }
            },
            confirmText = stringResource(R.string.assistant_role_history_restore_action),
            confirmEnabled = !saving && canRestore,
            onConfirm = {
                if (!saving && canRestore) {
                    saving = true
                    scope.launch {
                        try {
                            val result = resultOf {
                                repo.restoreRoleRevision(assistant.id, selection.id, selection.expected, selection.generation)
                            }
                            val feedback = when (result) {
                                is Result.Success -> if (result.data) {
                                    R.string.assistant_role_history_restored
                                } else {
                                    R.string.assistant_role_history_changed
                                }
                                is Result.Error -> {
                                    io.zer0.common.Logger.w(
                                        "AssistantRoleHistory",
                                        "Cannot restore revision ${selection.id}",
                                        result.throwable,
                                    )
                                    R.string.assistant_role_history_failed
                                }
                            }
                            restore = null
                            MuseToast.show(resources.getString(feedback))
                        } finally {
                            saving = false
                        }
                    }
                }
            },
        )
    }
}
