package io.zer0.muse.miniphone.ui.misc

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.entity.MpRingtoneEntity
import io.zer0.muse.miniphone.data.misc.MpRingtoneStore
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme
import kotlinx.coroutines.flow.Flow

/**
 * 通话铃声页：选角色（含「通用」）与通话种类，填名字与素材地址即可加一段铃声；列表里能删。
 *
 * 纯渲染页面，状态与动作都由 Flow + 回调驱动，不碰 Room。
 * 取用走门面的 observeFor，它把空角色的通用铃声一并带出来 —— 选「通用」时看到的就是所有角色共用的那些。
 */
@Composable
internal fun MiniPhoneRingtoneScreen(
    ringtonesFor: (characterId: String, kind: String) -> Flow<List<MpRingtoneEntity>>,
    characters: List<MpCharacter>,
    onAdd: suspend (characterId: String, name: String, uri: String, kind: String) -> Unit,
    onDelete: suspend (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = MiniPhoneTheme.colors
    var selectedCharacter by rememberSaveable { mutableStateOf("") }
    var selectedKind by rememberSaveable { mutableStateOf(MpRingtoneStore.KIND_VOICE) }
    val owner = selectedCharacter.takeIf { id -> characters.any { it.id == id } }.orEmpty()
    val context = LocalContext.current
    val remove = io.zer0.muse.miniphone.ui.rememberMiniWrite()
    val preview = remember(context) { MiniPhoneRingtonePreview(context.applicationContext) }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { preview.stop() }
    DisposableEffect(preview, owner, selectedKind) {
        onDispose { preview.stop() }
    }
    val rows = key(owner, selectedKind) {
        remember(owner, selectedKind) { ringtonesFor(owner, selectedKind) }.collectAsStateWithLifecycle(emptyList()).value
    }
    val characterOptions = listOf(stringResource(R.string.mp_ringtone_general) to "") +
        characters.map { it.name to it.id }

    Column(modifier = Modifier.fillMaxSize().testTag(MiniPhoneMiscTags.Ringtone.PAGE).background(colors.background)) {
        MiscHeader(stringResource(R.string.mp_ringtone_title), MiniPhoneMiscTags.Ringtone.BACK, onBack)
        MiscChipRow(characterOptions, owner, tagFor = {
            if (it.isEmpty()) MiniPhoneMiscTags.Ringtone.GENERAL else MiniPhoneMiscTags.Ringtone.character(it)
        }) { selectedCharacter = it }
        Spacer(Modifier.size(4.dp))
        MiscChipRow(
            options = listOf(
                stringResource(R.string.mp_ringtone_voice) to MpRingtoneStore.KIND_VOICE,
                stringResource(R.string.mp_ringtone_video) to MpRingtoneStore.KIND_VIDEO,
            ),
            selected = selectedKind,
            tagFor = { MiniPhoneMiscTags.Ringtone.kind(it) },
        ) { selectedKind = it }
        key(owner, selectedKind) {
            RingtoneAddPanel(onAdd = { name, uri -> onAdd(owner, name, uri, selectedKind) })
        }
        if (preview.failed) {
            Text(
                text = stringResource(R.string.mp_voice_unavailable),
                color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = MiniPhoneTheme.dimens.pageMargin),
            )
        }
        if (rows.isEmpty()) {
            MiscEmpty(stringResource(R.string.mp_ringtone_empty), MiniPhoneMiscTags.Ringtone.EMPTY)
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = MiniPhoneTheme.dimens.pageMargin, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.id }) { item ->
                    RingtoneItemRow(
                        item = item,
                        previewing = preview.activeId == item.id,
                        onPreview = { preview.toggle(item.id, item.uri.toUri()) },
                        onDelete = { id ->
                            if (preview.activeId == id) preview.stop()
                            remove { onDelete(id) }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RingtoneAddPanel(onAdd: suspend (name: String, uri: String) -> Unit) {
    val save = io.zer0.muse.miniphone.ui.rememberMiniWrite()
    var name by rememberSaveable { mutableStateOf("") }
    var uri by rememberSaveable { mutableStateOf("") }
    var sourceError by remember { mutableStateOf(false) }
    val selectAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) {
            sourceError = selected.scheme != "content"
            uri = if (sourceError) "" else selected.toString()
        }
    }
    val canAdd = !save.busy && !sourceError && name.isNotBlank() && uri.isNotBlank()

    fun commit() {
        if (!canAdd) return
        val title = name
        val source = uri
        save {
            onAdd(title, source)
            if (title == name && source == uri) {
                name = ""
                uri = ""
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = MiniPhoneTheme.dimens.pageMargin, vertical = 4.dp)) {
        if (sourceError) Text(stringResource(R.string.mp_voice_unavailable))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = { Text(stringResource(R.string.mp_ringtone_name_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag(MiniPhoneMiscTags.Ringtone.NAME_INPUT),
        )
        Spacer(Modifier.size(6.dp))
        OutlinedTextField(
            value = uri,
            onValueChange = {
                uri = it
                sourceError = false
            },
            placeholder = { Text(stringResource(R.string.mp_ringtone_uri_hint)) },
            singleLine = true,
            keyboardActions = KeyboardActions(onDone = { commit() }),
            modifier = Modifier.fillMaxWidth().testTag(MiniPhoneMiscTags.Ringtone.URI_INPUT),
        )
        Spacer(Modifier.size(6.dp))
        FlowRow {
            TextButton(
                onClick = ::commit,
                enabled = canAdd,
                modifier = Modifier.testTag(MiniPhoneMiscTags.Ringtone.ADD),
            ) {
                Text(stringResource(R.string.mp_ringtone_add))
            }
            TextButton(enabled = !save.busy, onClick = {
                runCatching { selectAudio.launch(arrayOf("audio/*")) }.onFailure {
                    sourceError = true
                    uri = ""
                }
            }) {
                Text(stringResource(R.string.mp_ringtone_choose_file))
            }
        }
    }
}

@Composable
private fun RingtoneItemRow(item: MpRingtoneEntity, previewing: Boolean, onPreview: () -> Unit, onDelete: (String) -> Unit) {
    val colors = MiniPhoneTheme.colors
    val typography = MiniPhoneTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth().testTag(MiniPhoneMiscTags.Ringtone.item(item.id))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = item.name, style = typography.body.copy(color = colors.textPrimary), modifier = Modifier.weight(1f))
            if (item.characterId.isEmpty()) {
                Text(
                    text = stringResource(R.string.mp_ringtone_general),
                    style = typography.caption.copy(color = colors.accent),
                )
            }
        }
        Text(
            text = ringtoneKindLabel(item.kind),
            style = typography.caption.copy(color = colors.textSecondary),
            modifier = Modifier.padding(top = 2.dp),
        )
        TextButton(onClick = onPreview) {
            Text(stringResource(if (previewing) R.string.mp_chat_stop else R.string.mp_ringtone_preview))
        }
        MiscAction(
            label = stringResource(R.string.mp_memo_delete),
            tag = MiniPhoneMiscTags.Ringtone.delete(item.id),
            enabled = true,
        ) { onDelete(item.id) }
    }
}

@Composable
private fun ringtoneKindLabel(kind: String): String = when (kind) {
    MpRingtoneStore.KIND_VIDEO -> stringResource(R.string.mp_ringtone_video)
    else -> stringResource(R.string.mp_ringtone_voice)
}
