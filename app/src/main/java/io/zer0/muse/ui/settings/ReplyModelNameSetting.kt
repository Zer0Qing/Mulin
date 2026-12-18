package io.zer0.muse.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun rememberReplyModelNameUpdate(save: suspend (Boolean) -> Unit): (Boolean) -> Unit {
    val appScope: CoroutineScope = koinInject()
    val saveFailed = stringResource(R.string.common_save_failed)
    return remember(appScope, save, saveFailed) {
        { visible ->
            // Queue the write in click order and let it finish after the settings page closes.
            appScope.launch(start = CoroutineStart.UNDISPATCHED) {
                resultOf { save(visible) }.onError { _, error ->
                    Logger.w("ReplyModelNameSetting", "Could not save reply model name visibility", error)
                    MuseToast.show(saveFailed)
                }
            }
        }
    }
}
