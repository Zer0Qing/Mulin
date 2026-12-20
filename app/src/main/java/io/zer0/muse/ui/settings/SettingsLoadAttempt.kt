package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onEmpty

@Composable
internal fun rememberSettingsLoad(): SettingsLoadAttempt {
    var revision by remember { mutableIntStateOf(0) }
    return remember(revision) { SettingsLoadAttempt { revision++ } }
}

/** Retry subscribes to fresh streams. A slow first emission can still complete after the retry affordance appears. */
internal class SettingsLoadAttempt(private val retry: () -> Unit) {
    var failed by mutableStateOf(false)
        private set

    @Composable
    fun <T : Any> observe(source: Flow<T>): T? = key(this) {
        val guarded = remember(source) {
            source.onEmpty { failed = true }.catch { error ->
                Logger.w("SettingsLoad", "Could not read preference (${error.javaClass.simpleName})")
                failed = true
            }
        }
        guarded.collectAsStateWithLifecycle(initialValue = null).value
    }

    @Composable
    fun Pending(message: String = stringResource(R.string.common_load_failed)) {
        var timedOut by remember(this) { mutableStateOf(false) }
        LaunchedEffect(this) {
            delay(8_000)
            timedOut = true
        }
        if (failed || timedOut) MuseErrorStateBox(message = message, onRetry = retry) else MuseSpinner()
    }
}
