package io.zer0.muse.miniphone.ui.memo

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.db.entity.MpMemoEntity
import io.zer0.muse.miniphone.ui.icons.MiniPhoneIcons
import io.zer0.muse.miniphone.ui.launchGuarded
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MiniPhoneMemoScreen(
    memoFlow: kotlinx.coroutines.flow.Flow<List<MpMemoEntity>>,
    namesById: Map<String, String>,
    onSave: suspend (MpMemoEntity) -> Boolean,
    onDelete: suspend (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    val dimens = MiniPhoneTheme.dimens
    val typography = MiniPhoneTheme.typography
    val allMemos by memoFlow.collectAsStateWithLifecycle(null)
    var owner by rememberSaveable { mutableStateOf("") }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var draftId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var draft by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var showOwners by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val rows = remember(allMemos, owner) { allMemos.orEmpty().filter { it.characterId == owner } }
    val owners = remember(allMemos, namesById) {
        (listOf("") + namesById.keys + allMemos.orEmpty().map { it.characterId }).distinct()
    }
    val general = stringResource(R.string.mp_memo_personal)
    val unknown = stringResource(R.string.mp_memo_missing_character)
    val shareLabel = stringResource(R.string.mp_memo_share)
    val ownerLabel: (String) -> String = { id ->
        if (id.isEmpty()) general else namesById[id] ?: "$unknown · ${id.takeLast(8)}"
    }

    fun resetDraft() {
        editingId = null
        draftId = UUID.randomUUID().toString()
        draft = ""
        error = null
    }

    fun commit() {
        if (saving || draft.isBlank() || allMemos == null) return
        val targetId = editingId ?: draftId
        val previous = rows.firstOrNull { it.id == targetId }
        if (editingId != null && previous == null) {
            error = R.string.mp_memo_save_failed
            return
        }
        val targetOwner = owner
        val text = draft
        saving = true
        error = null
        scope.launchGuarded(
            "MiniPhoneMemo",
            "保存备忘录",
            onError = {
                saving = false
                error = R.string.mp_memo_save_failed
            },
        ) {
            val now = System.currentTimeMillis()
            if (onSave(MpMemoEntity(targetId, targetOwner, text, previous?.createdAt ?: now, now))) {
                resetDraft()
            } else {
                error = R.string.mp_memo_save_failed
            }
            saving = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(colors.background).testTag(MiniPhoneMemoTags.PAGE),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(MiniPhoneMemoTags.BACK)) {
                Icon(MiniPhoneIcons.Back, contentDescription = stringResource(R.string.mp_room_back), tint = colors.textPrimary)
            }
            Text(stringResource(R.string.mp_memo_title), style = typography.body, color = colors.textPrimary)
        }

        FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin)) {
            androidx.compose.foundation.layout.Box {
                TextButton(
                    onClick = { showOwners = true },
                    enabled = !saving && draft.isBlank() && editingId == null,
                ) {
                    Text(ownerLabel(owner))
                }
                DropdownMenu(expanded = showOwners, onDismissRequest = { showOwners = false }) {
                    owners.forEach { id ->
                        DropdownMenuItem(
                            text = { Text(ownerLabel(id)) },
                            onClick = {
                                owner = id
                                showOwners = false
                                error = null
                            },
                        )
                    }
                }
            }
            TextButton(
                enabled = rows.isNotEmpty(),
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, rows.joinToString("\n\n") { it.content })
                    try {
                        context.startActivity(Intent.createChooser(send, shareLabel))
                    } catch (unavailable: ActivityNotFoundException) {
                        io.zer0.common.Logger.w("MiniPhoneMemo", "找不到可接收备忘录的应用", unavailable)
                        error = R.string.mp_memo_share_failed
                    }
                },
            ) { Text(shareLabel) }
        }

        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text(stringResource(R.string.mp_memo_hint)) },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin).testTag(MiniPhoneMemoTags.INPUT),
        )
        FlowRow(modifier = Modifier.fillMaxWidth().padding(horizontal = dimens.pageMargin)) {
            Button(
                onClick = ::commit,
                enabled = !saving && draft.isNotBlank() && allMemos != null,
                modifier = Modifier.testTag(MiniPhoneMemoTags.ADD),
            ) { Text(stringResource(if (editingId == null) R.string.mp_memo_add else R.string.mp_save)) }
            if (draft.isNotBlank() || editingId != null) {
                TextButton(onClick = ::resetDraft, enabled = !saving) { Text(stringResource(R.string.mp_cancel)) }
            }
        }
        error?.let {
            Text(stringResource(it), color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = dimens.pageMargin))
        }

        if (allMemos != null && rows.isEmpty()) {
            Text(
                text = stringResource(R.string.mp_memo_empty),
                style = typography.caption,
                color = colors.textSecondary,
                modifier = Modifier.padding(dimens.pageMargin).testTag(MiniPhoneMemoTags.EMPTY),
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(dimens.pageMargin),
                verticalArrangement = Arrangement.spacedBy(dimens.pageMargin),
            ) {
                items(rows, key = { it.id }) { memo ->
                    Column(modifier = Modifier.fillMaxWidth().testTag(MiniPhoneMemoTags.row(memo.id))) {
                        Text(text = memo.content, style = typography.body, color = colors.textPrimary)
                        FlowRow {
                            TextButton(
                                enabled = !saving && draft.isBlank() && editingId == null,
                                onClick = {
                                    editingId = memo.id
                                    draft = memo.content
                                    error = null
                                },
                            ) { Text(stringResource(R.string.mp_memo_edit)) }
                            TextButton(
                                enabled = !saving && editingId != memo.id,
                                onClick = {
                                    scope.launchGuarded(
                                        "MiniPhoneMemo",
                                        "删除备忘录",
                                        onError = { error = R.string.mp_memo_delete_failed },
                                    ) { onDelete(memo.id) }
                                },
                                modifier = Modifier.testTag(MiniPhoneMemoTags.delete(memo.id)),
                            ) { Text(stringResource(R.string.mp_memo_delete)) }
                        }
                    }
                }
            }
        }
    }
}
