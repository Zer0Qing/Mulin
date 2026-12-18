package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AuxiliaryImageChoices(sessionId: String, images: List<String>, onAllBlocked: (Boolean) -> Unit) {
    val context = LocalContext.current
    val keys by androidx.compose.runtime.key(sessionId, images) {
        produceState(emptyList<String>()) {
            value = withContext(Dispatchers.Default) { images.map(::privateVisualFingerprint) }
        }
    }
    var blocked by remember(sessionId) { mutableStateOf(DraftPrivateVisualMarks.saved(context, sessionId)) }
    androidx.compose.runtime.LaunchedEffect(keys, blocked) {
        onAllBlocked(keys.isNotEmpty() && keys.all { it in blocked })
    }
    if (keys.isEmpty()) return
    Text(stringResource(R.string.vision_helper_choice_scope), style = MaterialTheme.typography.labelSmall)
    keys.forEachIndexed { index, key ->
        val enabled = key !in blocked
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget).clip(MuseShapes.small)
                .toggleable(value = enabled, role = Role.Checkbox) { allowed ->
                    DraftPrivateVisualMarks.setBlocked(context, sessionId, key, !allowed)
                    blocked = DraftPrivateVisualMarks.saved(context, sessionId)
                },
        ) {
            MuseCheckbox(checked = enabled, onCheckedChange = null)
            Text(
                text = stringResource(R.string.vision_helper_allow_image, index + 1),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
