package io.zer0.muse.ui.chat

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.muse.ui.common.state.MuseSpinner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
internal fun rememberListAction(): ListActionState {
    val scope = rememberCoroutineScope()
    return remember(scope) { ListActionState(scope) }
}

internal class ListActionState(private val scope: CoroutineScope) {
    var pending by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun submit(onSuccess: () -> Unit, operation: suspend () -> Boolean) {
        if (pending) return
        failed = false
        pending = true
        scope.launch(Dispatchers.Main.immediate) {
            try {
                failed = !operation()
                if (!failed) onSuccess()
            } finally {
                pending = false
            }
        }
    }
}

@Composable
internal fun ListActionFeedback(action: ListActionState, @StringRes failure: Int) {
    if (action.pending) MuseSpinner()
    if (action.failed) {
        Text(
            text = stringResource(failure),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
