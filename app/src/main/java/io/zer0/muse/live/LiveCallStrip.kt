package io.zer0.muse.live

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.delay

@Composable
internal fun LiveCallStrip(viewModel: ChatViewModel, sessionId: String?) {
    val call by LiveCalls.call.collectAsStateWithLifecycle()
    val active = call?.takeIf { it.viewModel === viewModel && it.origin.sessionId == sessionId } ?: return
    val expanded by active.expanded.collectAsStateWithLifecycle()
    if (expanded) return
    val state by active.session.state.collectAsStateWithLifecycle()
    val startedAt = state.connectedAt
    val seconds by produceState(0L, startedAt) {
        if (startedAt == null) return@produceState
        while (true) {
            val elapsed = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            value = elapsed / 1_000
            delay(1_000 - elapsed % 1_000)
        }
    }
    val title = stringResource(R.string.live_call_notification_title)
    val detail = when {
        state.failure != null && !state.connected -> stringResource(R.string.live_disconnected)
        startedAt == null -> stringResource(R.string.live_connecting)
        else -> DateUtils.formatElapsedTime(seconds)
    }
    val action = stringResource(R.string.live_call_return)
    val muted = stringResource(R.string.live_muted).takeIf { state.muted }
    Surface(
        onClick = active::expand,
        modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen).heightIn(min = MuseIconSizes.touchTarget)
            .semantics {
                contentDescription = action
                if (muted != null) stateDescription = muted
            },
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tightGap),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MuseIcons.phone, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            if (muted != null) Text(muted, style = MaterialTheme.typography.labelMedium)
            Text(detail, style = MaterialTheme.typography.labelMedium)
        }
    }
}
