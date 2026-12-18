package io.zer0.muse.miniphone.ui.roleplay

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.data.db.entity.MpRpSaveEntity
import io.zer0.muse.miniphone.data.db.entity.MpRpScriptEntity
import io.zer0.muse.miniphone.ui.launchGuarded
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

internal sealed interface RoleplayDeletion {
    val title: String
    val triggerTag: String
    val actionRes: Int
    val scopeRes: Int

    data class Script(val script: MpRpScriptEntity) : RoleplayDeletion {
        override val title get() = script.title
        override val triggerTag get() = MiniPhoneRoleplayTags.scriptMenu(script.id)
        override val actionRes get() = R.string.mp_rp_delete_script
        override val scopeRes get() = R.string.mp_rp_delete_script_scope
    }

    data class Save(val scriptTitle: String, val save: MpRpSaveEntity) : RoleplayDeletion {
        override val title get() = save.title
        override val triggerTag get() = MiniPhoneRoleplayTags.deleteSave(save.id)
        override val actionRes get() = R.string.mp_rp_delete_save
        override val scopeRes get() = R.string.mp_rp_delete_save_scope
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoleplayDeleteDialog(
    target: RoleplayDeletion,
    onDismiss: (Boolean) -> Unit,
    onConfirm: suspend () -> Boolean,
    onDeleted: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(target) { mutableStateOf(false) }
    var error by remember(target) { mutableStateOf<Int?>(null) }
    val stale = error == R.string.mp_rp_delete_stale
    val colors = MaterialTheme.colorScheme
    val margin = MiniPhoneTheme.dimens.pageMargin

    fun dismiss() {
        if (!busy) onDismiss(stale)
    }

    fun submit() {
        if (busy || stale) return
        busy = true
        error = null
        scope.launchGuarded("MiniPhoneRoleplay", "Delete", onError = { error = R.string.mp_rp_delete_failed }) {
            try {
                if (onConfirm()) onDeleted() else error = R.string.mp_rp_delete_stale
            } finally {
                busy = false
            }
        }
    }

    Dialog(onDismissRequest = ::dismiss) {
        Surface(
            modifier = Modifier.testTag(MiniPhoneRoleplayTags.DELETE_DIALOG),
            shape = MaterialTheme.shapes.extraLarge,
            color = MiniPhoneTheme.colors.surface,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(margin),
                verticalArrangement = Arrangement.spacedBy(margin),
            ) {
                Text(
                    text = stringResource(R.string.mp_rp_delete_target, target.title),
                    modifier = Modifier.fillMaxWidth().semantics { heading() },
                    textAlign = TextAlign.Center,
                    style = MiniPhoneTheme.typography.title,
                )
                if (target is RoleplayDeletion.Save) {
                    Text(
                        text = stringResource(
                            R.string.mp_rp_save_context,
                            target.scriptTitle,
                            stringResource(R.string.mp_rp_turn, target.save.turn),
                        ),
                        color = colors.onSurfaceVariant,
                        style = MiniPhoneTheme.typography.caption,
                    )
                }
                Text(stringResource(target.scopeRes), style = MiniPhoneTheme.typography.body)
                error?.let { errorRes ->
                    Text(
                        text = stringResource(errorRes),
                        color = colors.error,
                        style = MiniPhoneTheme.typography.caption,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag(MiniPhoneRoleplayTags.DELETE_ERROR),
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(margin / 2),
                    verticalArrangement = Arrangement.spacedBy(margin / 2),
                ) {
                    FilledTonalButton(
                        onClick = ::dismiss,
                        enabled = !busy,
                        modifier = Modifier.weight(1f).then(roleplayFocusOnReturn(true))
                            .testTag(MiniPhoneRoleplayTags.DELETE_CANCEL),
                    ) { Text(stringResource(if (stale) R.string.mp_rp_close else R.string.mp_cancel)) }
                    Button(
                        onClick = ::submit,
                        enabled = !busy && !stale,
                        modifier = Modifier.weight(1f).testTag(MiniPhoneRoleplayTags.DELETE_CONFIRM),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                    ) { Text(stringResource(target.actionRes)) }
                }
            }
        }
    }
}
