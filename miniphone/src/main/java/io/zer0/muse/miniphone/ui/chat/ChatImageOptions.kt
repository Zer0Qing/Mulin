package io.zer0.muse.miniphone.ui.chat

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.zer0.muse.miniphone.ui.shell.MiniTextAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import io.zer0.muse.miniphone.R
import io.zer0.muse.miniphone.ui.theme.MiniPhoneTheme

@Composable
internal fun ChatImageOptions(
    viewModel: MiniPhoneChatViewModel,
    owner: String,
    pick: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var gallery by remember(owner) { mutableStateOf(false) }
    var viewing by remember(owner) { mutableStateOf<String?>(null) }
    val images = remember(viewModel, owner) { viewModel.findableImages(owner) }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = androidx.compose.material3.MaterialTheme.shapes.large) {
            val saved = if (gallery) images.collectAsState(emptyList()).value else emptyList()
            val current = saved.firstOrNull { it.id == viewing }?.mediaUri
            if (current != null) {
                MiniPhoneImageViewer(current) { viewing = null }
            } else {
                LazyColumn(Modifier.fillMaxWidth().padding(MiniPhoneTheme.dimens.pageMargin)) {
                    if (gallery) {
                        item {
                            MiniTextAction(stringResource(R.string.mp_back_cd), { gallery = false })
                        }
                        if (saved.isEmpty()) item { Text(stringResource(R.string.mp_lookup_empty)) }
                        items(saved, key = { it.id }) { message ->
                            BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = MiniPhoneTheme.dimens.pageMargin)) {
                                ChatImageBubble(message, maxWidth, onOpen = { viewing = message.id })
                            }
                        }
                    } else {
                        item { Text(stringResource(R.string.mp_local_picture_hint)) }
                        item {
                            MiniTextAction(stringResource(R.string.mp_use_once), { pick(false) }, Modifier.fillMaxWidth())
                        }
                        item {
                            MiniTextAction(stringResource(R.string.mp_allow_lookup), { pick(true) }, Modifier.fillMaxWidth())
                        }
                        item {
                            MiniTextAction(stringResource(R.string.mp_lookup_images), { gallery = true }, Modifier.fillMaxWidth())
                        }
                    }
                    item {
                        MiniTextAction(stringResource(R.string.mp_cancel), onClose, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
